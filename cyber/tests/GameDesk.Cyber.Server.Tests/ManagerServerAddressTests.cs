using Xunit;
using GameDesk.Cyber.Manager.Presentation;
using GameDesk.Cyber.Manager.Services;

namespace GameDesk.Cyber.Server.Tests;

/// <summary>
/// The login screen must address the shop server the installer provisions: HTTPS on the server port.
/// These cover the address rules that a fresh install and an install upgraded from an older build hit.
/// </summary>
public sealed class ManagerServerAddressTests
{
    private static int Port => ServerAddress.ServerPort;

    [Fact]
    public void DefaultAddressIsHttpsOnTheServerPort()
    {
        var address = ServerAddress.Default();

        Assert.Equal(Uri.UriSchemeHttps, address.Scheme);
        Assert.Equal("127.0.0.1", address.Host);
        Assert.Equal(Port, address.Port);
    }

    [Theory]
    [InlineData("http://127.0.0.1:5180", "https://127.0.0.1:5180/")]
    [InlineData("http://127.0.0.1:5180/", "https://127.0.0.1:5180/")]
    [InlineData("127.0.0.1:5180", "https://127.0.0.1:5180/")]
    [InlineData("https://DESKTOP-SHOP:5180", "https://desktop-shop:5180/")]
    [InlineData("DESKTOP-SHOP", "https://desktop-shop:5180/")]
    public void StoredAddressesAreCorrectedToHttpsOnTheServerPort(string stored, string expected)
    {
        var address = ServerAddress.TryNormalize(stored);

        Assert.NotNull(address);
        Assert.Equal(expected, address!.ToString());
    }

    [Fact]
    public void AnotherPortKeepsTheSchemeTheOperatorTyped()
    {
        // A development server on its own port is plain HTTP; it must not be rewritten.
        var address = ServerAddress.TryNormalize("http://127.0.0.1:6200");

        Assert.NotNull(address);
        Assert.Equal("http://127.0.0.1:6200/", address!.ToString());
    }

    [Theory]
    [InlineData("")]
    [InlineData("   ")]
    [InlineData("ftp://127.0.0.1:5180")]
    public void UnusableAddressesAreRejected(string text)
    {
        Assert.Null(ServerAddress.TryNormalize(text));
    }

    [Fact]
    public void HttpsIsTriedBeforeHttpForTheSameHostAndPort()
    {
        var candidates = ServerAddress.Candidates(new Uri("https://127.0.0.1:5180/"));

        Assert.Equal(2, candidates.Count);
        Assert.Equal("https://127.0.0.1:5180/", candidates[0].ToString());
        Assert.Equal("http://127.0.0.1:5180/", candidates[1].ToString());
    }

    [Fact]
    public void AnHttpAddressStillProbesHttpsFirst()
    {
        var candidates = ServerAddress.Candidates(new Uri("http://127.0.0.1:6200/"));

        Assert.Equal("https://127.0.0.1:6200/", candidates[0].ToString());
        Assert.Equal("http://127.0.0.1:6200/", candidates[1].ToString());
    }

    [Theory]
    [InlineData(ServerConnectionFailure.TlsHandshake, ArabicErrors.SchemeMismatch)]
    [InlineData(ServerConnectionFailure.CertificateRejected, ArabicErrors.CertificateNotTrusted)]
    [InlineData(ServerConnectionFailure.ConnectionRefused, ArabicErrors.ConnectionRefused)]
    [InlineData(ServerConnectionFailure.HostNotFound, ArabicErrors.HostUnknown)]
    [InlineData(ServerConnectionFailure.ServerRejected, ArabicErrors.ServerRejected)]
    [InlineData(ServerConnectionFailure.InvalidAddress, ArabicErrors.InvalidAddress)]
    public void EachConnectionFailureNamesItsOwnCause(ServerConnectionFailure failure, string expected)
    {
        var message = ArabicErrors.Describe(
            new ServerConnectionException(failure, "https://127.0.0.1:5180", "detail"));

        Assert.Equal(expected, message);
        Assert.NotEqual(ArabicErrors.ServerUnreachable, message);
    }

    [Fact]
    public void ATransportTimeoutIsReportedAsASlowServer()
    {
        var message = ArabicErrors.Describe(
            new ServerConnectionException(ServerConnectionFailure.Timeout, "https://127.0.0.1:5180", "detail"));

        Assert.Equal(ArabicErrors.ServerSlow, message);
    }

    [Fact]
    public void ARefusedConnectionIsClassifiedFromTheTransportError()
    {
        var refused = new HttpRequestException(
            "Connection refused",
            new System.Net.Sockets.SocketException((int)System.Net.Sockets.SocketError.ConnectionRefused));

        Assert.Equal(ServerConnectionFailure.ConnectionRefused, ServerConnection.Classify(refused));
    }

    [Fact]
    public void AnUnknownHostIsClassifiedFromTheTransportError()
    {
        var unknown = new HttpRequestException(
            "No such host is known",
            new System.Net.Sockets.SocketException((int)System.Net.Sockets.SocketError.HostNotFound));

        Assert.Equal(ServerConnectionFailure.HostNotFound, ServerConnection.Classify(unknown));
    }

    [Fact]
    public void ARejectedCertificateIsClassifiedApartFromAHandshakeFailure()
    {
        var rejected = new HttpRequestException(
            "The SSL connection could not be established.",
            new System.Security.Authentication.AuthenticationException(
                "The remote certificate was rejected by the provided RemoteCertificateValidationCallback."));

        Assert.Equal(ServerConnectionFailure.CertificateRejected, ServerConnection.Classify(rejected));

        var handshake = new HttpRequestException(
            "The SSL connection could not be established.",
            new System.Security.Authentication.AuthenticationException("The handshake failed due to an unexpected packet format."));

        Assert.Equal(ServerConnectionFailure.TlsHandshake, ServerConnection.Classify(handshake));
    }

    [Fact]
    public void AConnectionFailureCountsAsADisconnectedServer()
    {
        Assert.True(ArabicErrors.IsConnectionFailure(
            new ServerConnectionException(ServerConnectionFailure.TlsHandshake, "https://127.0.0.1:5180", "detail")));
    }
}
