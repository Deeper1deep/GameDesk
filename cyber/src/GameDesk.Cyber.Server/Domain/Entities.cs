namespace GameDesk.Cyber.Server.Domain;

public enum CyberDeviceStatus { PendingApproval, Online, Offline, Busy, Maintenance }
public enum CyberSessionStatus { Running, Paused, Completed, Cancelled }
public enum CyberDeviceCommandStatus { Pending, Leased, Completed, Failed, Expired }
public enum CyberGameDeploymentStatus { Queued, Downloading, Completed, Failed }
public enum CyberUserRole { Owner, Manager, Cashier }

public sealed class CyberUser
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public string UserName { get; set; } = string.Empty;
    public string NormalizedUserName { get; set; } = string.Empty;
    public string DisplayName { get; set; } = string.Empty;
    public string PasswordVerifier { get; set; } = string.Empty;
    public CyberUserRole Role { get; set; } = CyberUserRole.Cashier;
    public bool IsEnabled { get; set; } = true;
    public DateTimeOffset CreatedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? LastLoginAtUtc { get; set; }
    public ICollection<CyberManagerToken> Tokens { get; } = new List<CyberManagerToken>();
    public ICollection<CyberDeviceCommand> CreatedDeviceCommands { get; } = new List<CyberDeviceCommand>();
}

public sealed class CyberManagerToken
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public Guid UserId { get; set; }
    public CyberUser User { get; set; } = null!;
    public string TokenHash { get; set; } = string.Empty;
    public DateTimeOffset CreatedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset ExpiresAtUtc { get; set; }
    public DateTimeOffset? RevokedAtUtc { get; set; }
}

public sealed class CyberPairingInvitation
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public string CodeHash { get; set; } = string.Empty;
    public Guid CreatedByUserId { get; set; }
    public CyberUser CreatedByUser { get; set; } = null!;
    public DateTimeOffset CreatedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset ExpiresAtUtc { get; set; }
    public DateTimeOffset? RedeemedAtUtc { get; set; }
}

public sealed class CyberDevice
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public string DeviceCode { get; set; } = string.Empty;
    public string DisplayName { get; set; } = string.Empty;
    public string MachineName { get; set; } = string.Empty;
    public string OperatingSystem { get; set; } = string.Empty;
    public string AgentVersion { get; set; } = string.Empty;
    public string LauncherVersion { get; set; } = string.Empty;
    public string? CredentialHash { get; set; }
    public string? PublicKeySpki { get; set; }
    public string? CertificateThumbprint { get; set; }
    public CyberDeviceStatus Status { get; set; } = CyberDeviceStatus.PendingApproval;
    public bool IsEnabled { get; set; } = true;
    public bool SessionCleanupPending { get; set; } = true;
    public DateTimeOffset RegisteredAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? LastSeenAtUtc { get; set; }
    public double? CpuUsagePercent { get; set; }
    public long? MemoryUsedBytes { get; set; }
    public long? MemoryTotalBytes { get; set; }
    public long? FreeDiskBytes { get; set; }
    public ICollection<CyberSession> Sessions { get; } = new List<CyberSession>();
    public ICollection<CyberDeviceCommand> Commands { get; } = new List<CyberDeviceCommand>();
}

public sealed class CyberSession
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public Guid DeviceId { get; set; }
    public CyberDevice Device { get; set; } = null!;
    public string? CustomerName { get; set; }
    public CyberSessionStatus Status { get; set; } = CyberSessionStatus.Running;
    public DateTimeOffset StartedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? LastResumedAtUtc { get; set; }
    public DateTimeOffset? EndedAtUtc { get; set; }
    public long AccumulatedActiveMilliseconds { get; set; }
    public long HourlyRateMinor { get; set; }
    public long MinimumChargeMinor { get; set; }
    public long RoundingBucketMilliseconds { get; set; }
    public string RoundingMode { get; set; } = "Nearest";
    public long? PlannedDurationMilliseconds { get; set; }
    public long? FinalPlayChargeMinor { get; set; }
    public string? IdempotencyKey { get; set; }
    public long? RunningSinceWallMilliseconds { get; set; }
    public long? RunningSinceMonotonicMilliseconds { get; set; }
    public long? RunningSinceBootId { get; set; }
    public ICollection<CyberSessionEvent> Events { get; } = new List<CyberSessionEvent>();
}

public sealed class CyberPricingSettings
{
    public int Id { get; set; } = 1;
    public long HourlyRateMinor { get; set; }
    public long MinimumChargeMinor { get; set; }
    public long RoundingBucketMilliseconds { get; set; } = 60_000;
    public string RoundingMode { get; set; } = "Nearest";
    public DateTimeOffset UpdatedAtUtc { get; set; } = DateTimeOffset.UnixEpoch;
}

public sealed class CyberSessionEvent
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public Guid SessionId { get; set; }
    public CyberSession Session { get; set; } = null!;
    public string EventType { get; set; } = string.Empty;
    public string IdempotencyKey { get; set; } = string.Empty;
    public Guid? ActorUserId { get; set; }
    public DateTimeOffset OccurredAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public long AccumulatedActiveMilliseconds { get; set; }
    public long? ChargeMinor { get; set; }
    public long? AddedDurationMilliseconds { get; set; }
}

public sealed class CyberCommandReceipt
{
    public Guid CommandId { get; set; }
    public Guid DeviceId { get; set; }
    public CyberDevice Device { get; set; } = null!;
    public string CommandType { get; set; } = string.Empty;
    public string PayloadSha256 { get; set; } = string.Empty;
    public string Status { get; set; } = "Received";
    public DateTimeOffset ReceivedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? CompletedAtUtc { get; set; }
    public string? ResultCode { get; set; }
}

public sealed class CyberDeviceCommand
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public Guid DeviceId { get; set; }
    public CyberDevice Device { get; set; } = null!;
    public Guid CreatedByUserId { get; set; }
    public CyberUser CreatedByUser { get; set; } = null!;
    public string CommandType { get; set; } = string.Empty;
    public string PayloadJson { get; set; } = "{}";
    public Guid IdempotencyKey { get; set; }
    public CyberDeviceCommandStatus Status { get; set; } = CyberDeviceCommandStatus.Pending;
    public DateTimeOffset CreatedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset ExpiresAtUtc { get; set; }
    public DateTimeOffset? ClaimedAtUtc { get; set; }
    public DateTimeOffset? LeaseExpiresAtUtc { get; set; }
    public DateTimeOffset? CompletedAtUtc { get; set; }
    public int AttemptCount { get; set; }
    public string? ResultCode { get; set; }
    public string? ResultMessage { get; set; }
}

public sealed class CyberGame
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public string Name { get; set; } = string.Empty;
    public string Description { get; set; } = string.Empty;
    public string Category { get; set; } = "Other";
    public int SortOrder { get; set; }
    public bool IsEnabled { get; set; } = true;
    public DateTimeOffset CreatedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset UpdatedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public ICollection<CyberGameInstallation> Installations { get; } = new List<CyberGameInstallation>();
    public ICollection<CyberGameRelease> Releases { get; } = new List<CyberGameRelease>();
}

public sealed class CyberGameInstallation
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public Guid GameId { get; set; }
    public CyberGame Game { get; set; } = null!;
    public Guid DeviceId { get; set; }
    public CyberDevice Device { get; set; } = null!;
    public string ExecutablePath { get; set; } = string.Empty;
    public string WorkingDirectory { get; set; } = string.Empty;
    public string Arguments { get; set; } = string.Empty;
    public bool IsEnabled { get; set; } = true;
    public DateTimeOffset UpdatedAtUtc { get; set; } = DateTimeOffset.UtcNow;
}


public sealed class CyberGameRelease
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public Guid GameId { get; set; }
    public CyberGame Game { get; set; } = null!;
    public string Version { get; set; } = string.Empty;
    public string Channel { get; set; } = "stable";
    public string PackageFileName { get; set; } = string.Empty;
    public string PackageSha256 { get; set; } = string.Empty;
    public long PackageSizeBytes { get; set; }
    public string ManifestJson { get; set; } = "[]";
    public DateTimeOffset CreatedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public ICollection<CyberGameDeployment> Deployments { get; } = new List<CyberGameDeployment>();
}

public sealed class CyberGameDeployment
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public Guid ReleaseId { get; set; }
    public CyberGameRelease Release { get; set; } = null!;
    public Guid DeviceId { get; set; }
    public CyberDevice Device { get; set; } = null!;
    public CyberGameDeploymentStatus Status { get; set; } = CyberGameDeploymentStatus.Queued;
    public int AttemptCount { get; set; }
    public DateTimeOffset CreatedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset UpdatedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? LeaseExpiresAtUtc { get; set; }
    public DateTimeOffset? CompletedAtUtc { get; set; }
    public string? ResultMessage { get; set; }
}
