using System.Net.Http;

namespace GameDesk.Cyber.Manager.Services;

/// <summary>Why the Manager could not reach the shop server, in terms the operator can act on.</summary>
public enum ServerConnectionFailure
{
    /// <summary>The address is not a usable http or https address.</summary>
    InvalidAddress,

    /// <summary>The TLS handshake failed: the address and the listener do not agree on the scheme.</summary>
    TlsHandshake,

    /// <summary>The server answered, but its certificate is not trusted by this machine.</summary>
    CertificateRejected,

    /// <summary>Nothing accepted the connection: the server is not running on that port.</summary>
    ConnectionRefused,

    /// <summary>The host name in the address does not resolve on this network.</summary>
    HostNotFound,

    /// <summary>The address did not answer in time.</summary>
    Timeout,

    /// <summary>Something answered, but not with a healthy shop server.</summary>
    ServerRejected
}

/// <summary>
/// A failed connection attempt, carrying the reason and the address the Manager settled on, so the
/// operator sees the real cause instead of "can't reach the server".
/// </summary>
public sealed class ServerConnectionException : Exception
{
    public ServerConnectionException(
        ServerConnectionFailure failure,
        string address,
        string detail,
        Exception? innerException = null)
        : base(detail, innerException)
    {
        Failure = failure;
        Address = address;
    }

    public ServerConnectionFailure Failure { get; }

    public string Address { get; }
}

/// <summary>
/// Turns one typed or stored server address into a working connection. The Manager asks the server
/// which scheme it speaks instead of assuming: HTTPS first, then the other scheme, and only then a
/// named failure. A stale http address saved by an earlier build is corrected on the way in.
/// </summary>
public static class ServerConnection
{
    public static async Task<CyberApiClient> ConnectAsync(
        string? addressText,
        CancellationToken cancellationToken = default)
    {
        var address = ServerAddress.TryNormalize(addressText)
            ?? throw new ServerConnectionException(
                ServerConnectionFailure.InvalidAddress,
                addressText?.Trim() ?? string.Empty,
                "The server address is not a usable http or https address.");

        var failures = new List<(Uri Address, ServerConnectionFailure Failure, Exception Error)>();
        foreach (var candidate in ServerAddress.Candidates(address))
        {
            var client = new CyberApiClient(candidate);
            try
            {
                await client.ProbeAsync(cancellationToken);
                return client;
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                client.Dispose();
                throw;
            }
            catch (Exception exception)
            {
                failures.Add((candidate, Classify(exception), exception));
                client.Dispose();
            }
        }

        throw BuildFailure(failures, address);
    }

    /// <summary>What went wrong on one attempt, read from the transport error rather than guessed.</summary>
    public static ServerConnectionFailure Classify(Exception exception)
    {
        switch (exception)
        {
            case ServerConnectionException connection:
                return connection.Failure;
            case OperationCanceledException:
                return ServerConnectionFailure.Timeout;
            case HttpRequestException request:
                return request.HttpRequestError switch
                {
                    HttpRequestError.NameResolutionError => ServerConnectionFailure.HostNotFound,
                    HttpRequestError.SecureConnectionError => ClassifySecure(request),
                    HttpRequestError.ConnectionError => ServerConnectionFailure.ConnectionRefused,
                    HttpRequestError.InvalidResponse => ServerConnectionFailure.ServerRejected,
                    _ => request.StatusCode is not null
                        ? ServerConnectionFailure.ServerRejected
                        : ClassifyByInner(request)
                };
            case System.Security.Authentication.AuthenticationException:
                return ServerConnectionFailure.TlsHandshake;
            default:
                return ServerConnectionFailure.ConnectionRefused;
        }
    }

    /// <summary>
    /// .NET reports a rejected certificate as a TLS failure with the chain error inside it. Those are
    /// different problems for the operator: one is fixed by re-running the installer so the shop
    /// certificate is trusted on this machine, the other by addressing the server differently.
    /// </summary>
    private static ServerConnectionFailure ClassifySecure(HttpRequestException request) =>
        HasCertificateProblem(request) ? ServerConnectionFailure.CertificateRejected : ServerConnectionFailure.TlsHandshake;

    private static bool HasCertificateProblem(HttpRequestException request)
    {
        for (var inner = request.InnerException; inner is not null; inner = inner.InnerException)
        {
            if (inner.Message.Contains("RemoteCertificate", StringComparison.OrdinalIgnoreCase) ||
                inner.Message.Contains("certificate chain", StringComparison.OrdinalIgnoreCase) ||
                inner.Message.Contains("certificate name", StringComparison.OrdinalIgnoreCase) ||
                inner.Message.Contains("certificate is invalid", StringComparison.OrdinalIgnoreCase))
            {
                return true;
            }
        }

        return false;
    }

    private static ServerConnectionFailure ClassifyByInner(HttpRequestException request)
    {
        for (var inner = request.InnerException; inner is not null; inner = inner.InnerException)
        {
            switch (inner)
            {
                case System.Net.Sockets.SocketException socket:
                    return socket.SocketErrorCode switch
                    {
                        System.Net.Sockets.SocketError.HostNotFound => ServerConnectionFailure.HostNotFound,
                        System.Net.Sockets.SocketError.ConnectionRefused => ServerConnectionFailure.ConnectionRefused,
                        System.Net.Sockets.SocketError.TimedOut => ServerConnectionFailure.Timeout,
                        _ => ServerConnectionFailure.ConnectionRefused
                    };
                case System.Security.Authentication.AuthenticationException:
                    return ClassifySecure(request);
            }
        }

        return ServerConnectionFailure.ConnectionRefused;
    }

    /// <summary>
    /// Reports the most useful failure of the two attempts: a certificate or TLS problem explains more
    /// than "nothing is listening", and both are reported against the HTTPS address the server should
    /// be reachable on.
    /// </summary>
    private static ServerConnectionException BuildFailure(
        List<(Uri Address, ServerConnectionFailure Failure, Exception Error)> failures,
        Uri address)
    {
        var reported = failures
            .OrderByDescending(failure => Rank(failure.Failure))
            .First();
        var shownAddress = ServerAddress.Candidates(address)[0].ToString().TrimEnd('/');
        var detail = $"No shop server answered {shownAddress} or the same address over the other scheme. " +
                     $"Tried: {string.Join(", ", failures.Select(f => $"{f.Address.ToString().TrimEnd('/')} ({f.Failure})"))}.";

        return new ServerConnectionException(reported.Failure, shownAddress, detail, reported.Error);
    }

    private static int Rank(ServerConnectionFailure failure) => failure switch
    {
        ServerConnectionFailure.CertificateRejected => 6,
        ServerConnectionFailure.TlsHandshake => 5,
        ServerConnectionFailure.ServerRejected => 4,
        ServerConnectionFailure.ConnectionRefused => 3,
        ServerConnectionFailure.HostNotFound => 2,
        ServerConnectionFailure.Timeout => 1,
        _ => 0
    };
}
