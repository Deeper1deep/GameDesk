namespace GameDesk.Cyber.Server;

public sealed record AgentCompatibilityRequest(string AgentVersion, string ApiVersion);

public static class CyberAgentCompatibility
{
    public const string SupportedApiVersion = "1";
    public const string MinimumSupportedApiVersion = "1";
    public const string SupportedApiVersionHeader = "X-GameDesk-Supported-Api-Version";
    public const string MinimumApiVersionHeader = "X-GameDesk-Minimum-Api-Version";
    public const string AgentVersionHeader = "X-GameDesk-Agent-Version";
    public const string ApiVersionHeader = "X-GameDesk-Api-Version";

    public static string ServerVersion =>
        typeof(CyberAgentCompatibility).Assembly.GetName().Version?.ToString(3) ?? "unknown";

    public static bool IsApiVersionCompatible(string? apiVersion) =>
        string.Equals(apiVersion?.Trim(), SupportedApiVersion, StringComparison.Ordinal);

    // Missing version headers identify a legacy Agent. Preserve its existing
    // API behavior; only reject an Agent that explicitly negotiated an unknown API.
    public static bool ShouldRejectNegotiatedRequest(string? agentVersion, string? apiVersion) =>
        !string.IsNullOrWhiteSpace(agentVersion) &&
        !string.IsNullOrWhiteSpace(apiVersion) &&
        !IsApiVersionCompatible(apiVersion);
}
