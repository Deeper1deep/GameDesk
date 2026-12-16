namespace GameDesk.Cyber.Server.Domain;

public enum CyberDeviceStatus { PendingApproval, Online, Offline, Busy, Maintenance }
public enum CyberSessionStatus { Running, Paused, Completed, Cancelled }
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
    public DateTimeOffset RegisteredAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? LastSeenAtUtc { get; set; }
    public double? CpuUsagePercent { get; set; }
    public long? MemoryUsedBytes { get; set; }
    public long? MemoryTotalBytes { get; set; }
    public long? FreeDiskBytes { get; set; }
    public ICollection<CyberSession> Sessions { get; } = new List<CyberSession>();
}

public sealed class CyberSession
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public Guid DeviceId { get; set; }
    public CyberDevice Device { get; set; } = null!;
    public CyberSessionStatus Status { get; set; } = CyberSessionStatus.Running;
    public DateTimeOffset StartedAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? LastResumedAtUtc { get; set; }
    public DateTimeOffset? EndedAtUtc { get; set; }
    public long AccumulatedActiveMilliseconds { get; set; }
    public long HourlyRateMinor { get; set; }
    public long MinimumChargeMinor { get; set; }
    public long RoundingBucketMilliseconds { get; set; }
    public string RoundingMode { get; set; } = "Up";
    public long? PlannedDurationMilliseconds { get; set; }
    public long? FinalPlayChargeMinor { get; set; }
    public string? IdempotencyKey { get; set; }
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