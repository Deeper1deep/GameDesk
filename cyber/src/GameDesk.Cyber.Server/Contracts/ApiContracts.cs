namespace GameDesk.Cyber.Server.Contracts;

public sealed record BootstrapRequest(string BootstrapSecret, string UserName, string DisplayName, string Password);
public sealed record LoginRequest(string UserName, string Password);
public sealed record PairingInvitationResponse(string Code, DateTimeOffset ExpiresAtUtc);

public sealed record DeviceSummaryResponse(
    Guid Id, string DeviceCode, string DisplayName, string MachineName, string OperatingSystem,
    string AgentVersion, string LauncherVersion, string Status, DateTimeOffset? LastSeenAtUtc,
    double? CpuUsagePercent, long? MemoryUsedBytes, long? MemoryTotalBytes, long? FreeDiskBytes,
    bool SessionCleanupPending,
    DateTimeOffset? SessionCleanupPendingSinceUtc,
    DateTimeOffset? SessionCleanupStalledAtUtc,
    string? SessionCleanupLastError);

public sealed record UpdateCyberPricingRequest(
    long HourlyRateMinor, long MinimumChargeMinor, long RoundingBucketMilliseconds, string RoundingMode);
public sealed record StartCyberSessionRequest(
    Guid DeviceId, string? CustomerName, string? CustomerPhoneNumber, long? PlannedDurationMilliseconds, Guid IdempotencyKey);
public sealed record CyberSessionActionRequest(Guid IdempotencyKey);
public sealed record SetDeviceMaintenanceRequest(bool Enabled);

public sealed record ExtendCyberSessionRequest(int AdditionalMinutes, Guid IdempotencyKey);

public sealed record CheckoutCyberSessionRequest(
    string PaymentMethod, long ReceivedMinor, Guid IdempotencyKey);
public sealed record AdjustCyberInvoiceRequest(string Reason);
public sealed record OpenCyberShiftRequest(long OpeningFloatMinor);
public sealed record CloseCyberShiftRequest(long CountedCashMinor);
public sealed record CreateCyberExpenseRequest(
    string Description, string PaymentMethod, long AmountMinor);

public sealed record CreateCyberUserRequest(string UserName, string DisplayName, string Password, string Role);
public sealed record UpdateCyberUserRequest(string DisplayName, string Role, bool IsEnabled);
public sealed record ResetCyberUserPasswordRequest(string NewPassword);

public sealed record ReportAgentSessionCleanupFailureRequest(string Reason);
public sealed record OverrideCyberSessionCleanupRequest(string Reason, bool ProfileDeletionVerified);

public sealed record CyberCustomerSummaryResponse(
    Guid CustomerId, string Name, string? PhoneNumber, int SessionCount,
    DateTimeOffset CreatedAtUtc, DateTimeOffset LastSeenAtUtc);
public sealed record CyberCustomerSessionHistoryResponse(
    Guid SessionId, string DeviceName, string Status, DateTimeOffset StartedAtUtc,
    DateTimeOffset? EndedAtUtc, long ActiveMilliseconds, long? AmountMinor,
    string? InvoiceNumber, string? PaymentMethod, long? ReceivedMinor,
    long? ChangeMinor, DateTimeOffset? PaidAtUtc);
public sealed record CyberCustomerHistoryResponse(
    Guid CustomerId, string Name, string? PhoneNumber,
    DateTimeOffset CreatedAtUtc, DateTimeOffset LastSeenAtUtc,
    IReadOnlyList<CyberCustomerSessionHistoryResponse> Sessions);
