namespace GameDesk.Cyber.Agent;

public sealed class AgentOptions
{
    public const string SectionName = "GameDeskCyber";

    public string ServerUrl { get; set; } = string.Empty;
    public string PairingCode { get; set; } = string.Empty;
    public string DisplayName { get; set; } = string.Empty;
    public string AgentVersion { get; set; } = "0.1.0";
    public string LauncherVersion { get; set; } = "0.1.0";
    public int HeartbeatSeconds { get; set; } = 15;

    public Uri GetServerUri()
    {
        if (!Uri.TryCreate(ServerUrl.TrimEnd('/') + "/", UriKind.Absolute, out var uri) ||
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
}