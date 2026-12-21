namespace GameDesk.Cyber.Manager.Services;

/// <summary>
/// The shop server the installer provisions answers HTTPS only, on the port the installer chose.
/// A development server on the same port answers plain HTTP. The Manager therefore never trusts one
/// scheme blindly: it keeps the installer's HTTPS address as its default, corrects an http address on
/// the server port, and tries the other scheme before it tells the operator the server is unreachable.
/// </summary>
public static class ServerAddress
{
    public const int DefaultPort = 5180;

    /// <summary>The server port the Manager should assume: the installer's port when it is visible in the environment.</summary>
    public static int ServerPort
    {
        get
        {
            var configured = Environment.GetEnvironmentVariable("GameDesk__Cyber__Network__Port");
            return int.TryParse(configured, out var port) && port is >= 1024 and <= 65535
                ? port
                : DefaultPort;
        }
    }

    /// <summary>The address of the server on this machine: the installer always installs it as HTTPS.</summary>
    public static Uri Default() => new($"https://127.0.0.1:{ServerPort}/", UriKind.Absolute);

    public static string DefaultText => Default().ToString().TrimEnd('/');

    /// <summary>
    /// Reads what the operator typed, or what an older build stored. A missing scheme becomes https,
    /// and an http address on the server's own port becomes https: the installed server has no HTTP
    /// listener at all, so keeping http there can only fail. Any other port keeps the scheme the
    /// operator chose, because that is how a development server is addressed.
    /// </summary>
    public static Uri? TryNormalize(string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
            return null;

        var value = text.Trim();
        if (!value.Contains("://", StringComparison.Ordinal))
            value = "https://" + value;

        if (!Uri.TryCreate(value.TrimEnd('/') + "/", UriKind.Absolute, out var address))
            return null;
        if (address.Scheme != Uri.UriSchemeHttp && address.Scheme != Uri.UriSchemeHttps)
            return null;
        if (string.IsNullOrWhiteSpace(address.Host))
            return null;

        // "DESKTOP-SHOP" on its own means the shop server on this machine, so it gets the server port
        // rather than the scheme's default 443. An explicit port is always kept.
        if (address.IsDefaultPort)
            address = new UriBuilder(address) { Port = ServerPort }.Uri;

        if (address.Scheme == Uri.UriSchemeHttp && address.Port == ServerPort)
            address = new UriBuilder(address) { Scheme = Uri.UriSchemeHttps, Port = ServerPort }.Uri;

        return address;
    }

    /// <summary>
    /// The addresses to try, in order, for one host and port. HTTPS comes first because that is what
    /// the installer provisions; the other scheme follows so a development server still works and a
    /// wrong guess costs one quick probe instead of a dead login screen.
    /// </summary>
    public static IReadOnlyList<Uri> Candidates(Uri address)
    {
        var https = address.Scheme == Uri.UriSchemeHttps
            ? address
            : new UriBuilder(address) { Scheme = Uri.UriSchemeHttps }.Uri;
        var http = address.Scheme == Uri.UriSchemeHttp
            ? address
            : new UriBuilder(address) { Scheme = Uri.UriSchemeHttp }.Uri;
        return [https, http];
    }
}
