namespace GameDesk.Cyber.Agent;

public sealed class AgentOptions
{
    public const string SectionName = "GameDeskCyber";
    public const string SupportedApiVersion = "1";

    public string ServerUrl { get; set; } = string.Empty;
    public string PairingCode { get; set; } = string.Empty;
    public string DisplayName { get; set; } = string.Empty;
    public string AgentVersion { get; set; } = "0.1.0";
    public string LauncherVersion { get; set; } = "0.1.0";
    public int HeartbeatSeconds { get; set; } = 15;
    public int LoopbackPort { get; set; } = 5180;

    public Uri GetServerUri()
    {
        // A blank ServerUrl is only a fallback: the installed server listens on HTTPS, so the
        // fallback has to speak HTTPS too. A development server sets ServerUrl explicitly.
        var configuredUrl = string.IsNullOrWhiteSpace(ServerUrl)
            ? $"https://127.0.0.1:{SafeLoopbackPort}/"
            : ServerUrl.TrimEnd('/') + "/";
        if (!Uri.TryCreate(configuredUrl, UriKind.Absolute, out var uri) ||
            (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps))
        {
            throw new InvalidOperationException("GameDesk Cyber server URL is not configured.");
        }

        if (!uri.IsLoopback && uri.Scheme != Uri.UriSchemeHttps)
        {
            throw new InvalidOperationException("Remote GameDesk Cyber connections require HTTPS.");
        }

        return uri;
    }

    public int SafeHeartbeatSeconds => Math.Clamp(HeartbeatSeconds, 5, 120);

    public int SafeLoopbackPort => LoopbackPort is >= 1024 and <= 65535
        ? LoopbackPort
        : throw new InvalidOperationException("GameDesk Cyber loopback port must be between 1024 and 65535.");
}
