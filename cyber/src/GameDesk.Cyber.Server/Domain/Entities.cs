namespace GameDesk.Cyber.Server.Domain;

public enum CyberDeviceStatus
{
    PendingApproval,
    Online,
    Offline,
    Busy,
    Maintenance
}

public enum CyberSessionStatus
{
    Running,
    Paused,
    Completed,
    Cancelled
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
    public string? PublicKeySpki { get; set; }
    public string? CertificateThumbprint { get; set; }
    public CyberDeviceStatus Status { get; set; } = CyberDeviceStatus.PendingApproval;
    public bool IsEnabled { get; set; } = true;
    public DateTimeOffset RegisteredAtUtc { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? LastSeenAtUtc { get; set; }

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