namespace GameDesk.Cyber.Server.Contracts;

public sealed record BootstrapRequest(
    string BootstrapSecret,
    string UserName,
    string DisplayName,
    string Password);

public sealed record LoginRequest(string UserName, string Password);

public sealed record PairingInvitationResponse(string Code, DateTimeOffset ExpiresAtUtc);

public sealed record DeviceSummaryResponse(
    Guid Id,
    string DeviceCode,
    string DisplayName,
    string MachineName,
    string OperatingSystem,
    string AgentVersion,
    string LauncherVersion,
    string Status,
    DateTimeOffset? LastSeenAtUtc,
    double? CpuUsagePercent,
    long? MemoryUsedBytes,
    long? MemoryTotalBytes,
    long? FreeDiskBytes);