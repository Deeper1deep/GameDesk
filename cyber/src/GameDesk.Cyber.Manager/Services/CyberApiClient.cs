using System.Net;
using System.Net.Http;
using System.IO;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;

namespace GameDesk.Cyber.Manager.Services;

public sealed record ManagerLogin(
    string AccessToken,
    DateTimeOffset ExpiresAtUtc,
    Guid UserId,
    string DisplayName,
    string Role);

public sealed record ManagerIdentity(string? UserId, string? DisplayName, string? Role);

public sealed record DeviceSummary(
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
    long? FreeDiskBytes,
    bool SessionCleanupPending,
    DateTimeOffset? SessionCleanupPendingSinceUtc,
    DateTimeOffset? SessionCleanupStalledAtUtc,
    string? SessionCleanupLastError);

public sealed record DeviceCleanupOverrideResult(
    Guid DeviceId, bool SessionCleanupPending, DateTimeOffset? OverrideAtUtc);

public sealed record PairingInvitation(string Code, DateTimeOffset ExpiresAtUtc);

public sealed record DeviceMaintenanceResult(Guid DeviceId, bool Enabled, string Status);

public sealed record CyberPricing(
    long HourlyRateMinor,
    long MinimumChargeMinor,
    long RoundingBucketMilliseconds,
    string RoundingMode,
    DateTimeOffset UpdatedAtUtc,
    bool IsConfigured);

public sealed record CyberDeviceCommandView(
    Guid CommandId,
    Guid DeviceId,
    string CommandType,
    string Status,
    DateTimeOffset CreatedAtUtc,
    DateTimeOffset ExpiresAtUtc,
    DateTimeOffset? CompletedAtUtc,
    int AttemptCount,
    string? ResultCode,
    string? ResultMessage);

public sealed record CyberCustomerSummary(Guid CustomerId, string Name, string? PhoneNumber, int SessionCount, DateTimeOffset CreatedAtUtc, DateTimeOffset LastSeenAtUtc);
public sealed record CyberCustomerSessionHistory(Guid SessionId, string DeviceName, string Status, DateTimeOffset StartedAtUtc, DateTimeOffset? EndedAtUtc, long ActiveMilliseconds, long? AmountMinor, string? InvoiceNumber, string? PaymentMethod, long? ReceivedMinor, long? ChangeMinor, DateTimeOffset? PaidAtUtc)
{
    public string AmountText => AmountMinor is { } amount ? $"{amount / 100m:N2} EGP" : "—";
    public string PaymentText => PaymentMethod is null ? "Unpaid" : $"{PaymentMethod} • {ReceivedMinor.GetValueOrDefault() / 100m:N2} EGP";
}
public sealed record CyberCustomerHistory(Guid CustomerId, string Name, string? PhoneNumber, DateTimeOffset CreatedAtUtc, DateTimeOffset LastSeenAtUtc, IReadOnlyList<CyberCustomerSessionHistory> Sessions);

public sealed record CyberSessionSummary(
    Guid SessionId,
    Guid DeviceId,
    string DeviceName,
    string? CustomerName,
    string Status,
    DateTimeOffset StartedAtUtc,
    DateTimeOffset? EndedAtUtc,
    long ActiveMilliseconds,
    long EstimatedPlayChargeMinor,
    long HourlyRateMinor,
    long? PlannedDurationMilliseconds,
    long ExtraPurchasedMilliseconds,
    long? ExtraTimeRemainingMilliseconds,
    long? RemainingMilliseconds);

public sealed record CyberInvoice(
    Guid PaymentId, string InvoiceNumber, Guid SessionId, string DeviceName,
    DateTimeOffset SessionStartedAtUtc, DateTimeOffset SessionEndedAtUtc,
    long ActiveMilliseconds, long AmountMinor, string PaymentMethod,
    long ReceivedMinor, long ChangeMinor, string CashierDisplayName, DateTimeOffset PaidAtUtc,
    string Status, DateTimeOffset? RefundedAtUtc, string? RefundReason,
    DateTimeOffset? CancelledAtUtc, string? CancellationReason);

public sealed record CyberShift(
    Guid? ShiftId, bool IsOpen, string? OpenedBy, DateTimeOffset? OpenedAtUtc,
    long OpeningFloatMinor, long CashPaymentsMinor, long CashRefundsMinor, long CashExpensesMinor,
    long ExpectedCashMinor, DateTimeOffset? ClosedAtUtc,
    long? CountedCashMinor, long? CashDifferenceMinor);

public sealed record CyberExpense(
    Guid ExpenseId, string Description, string PaymentMethod, long AmountMinor, DateTimeOffset CreatedAtUtc);

public sealed record CyberCompletedSession(
    Guid SessionId, Guid DeviceId, string DeviceName, DateTimeOffset StartedAtUtc,
    DateTimeOffset? EndedAtUtc, long ActiveMilliseconds, long AmountDueMinor,
    bool IsPaid, string? InvoiceNumber);

public sealed record CyberDailyReport(
    DateOnly Date, long TotalSalesMinor, long CashSalesMinor, long CardSalesMinor,
    long WalletSalesMinor, long TransferSalesMinor, long TotalExpensesMinor,
    long CashExpensesMinor, long TotalRefundsMinor, long TotalCancelledMinor,
    long NetRevenueMinor, int PaidSessionsCount);

public sealed record CyberDevicePeriodReport(
    Guid DeviceId, string DeviceName, long RevenueMinor, int SessionsCount, double ActiveHours);
public sealed record CyberPeriodReport(
    DateOnly FromDate, DateOnly ToDate, long TotalRevenueMinor, long TotalRefundsMinor,
    long NetRevenueMinor, int SessionsCount, IReadOnlyList<CyberDevicePeriodReport> Devices);

public sealed record CyberManagedUser(
    Guid Id, string UserName, string DisplayName, string Role, bool IsEnabled,
    DateTimeOffset CreatedAtUtc, DateTimeOffset? LastLoginAtUtc);

public sealed record CyberAuditEntry(
    Guid Id, string ActorDisplayName, Guid ActorUserId, string Action,
    string TargetType, string TargetId, string DetailsJson, DateTimeOffset OccurredAtUtc);

public sealed record CyberGameCatalogItem(
    Guid GameId,
    string Name,
    string Description,
    string Category,
    int SortOrder,
    bool IsEnabled,
    int InstalledDeviceCount);

public sealed record CyberGameInstallationView(
    Guid GameId,
    Guid DeviceId,
    string ExecutablePath,
    string WorkingDirectory,
    string Arguments,
    bool IsEnabled,
    bool CustomerDataIsolationVerified,
    string CustomerDataReviewNotes,
    DateTimeOffset? CustomerDataReviewedAtUtc,
    DateTimeOffset UpdatedAtUtc);

public sealed record CyberGameReleaseView(
    Guid ReleaseId,
    Guid GameId,
    string GameName,
    string Version,
    string Channel,
    long PackageSizeBytes,
    string PackageSha256,
    int FileCount,
    DateTimeOffset CreatedAtUtc)
{
    public string DisplayLabel => $"{Version} • {Channel} • {FileCount:N0} files • {PackageSizeBytes / 1_048_576d:N0} MB";
}

public sealed record CyberGameDeploymentView(
    Guid DeploymentId,
    Guid ReleaseId,
    Guid DeviceId,
    string DeviceName,
    string GameName,
    string Version,
    string Status,
    int AttemptCount,
    string? ResultMessage,
    DateTimeOffset CreatedAtUtc,
    DateTimeOffset UpdatedAtUtc,
    DateTimeOffset? CompletedAtUtc)
{
    public string DisplayLabel => $"{DeviceName} • {Version} • {Status}" +
        (string.IsNullOrWhiteSpace(ResultMessage) ? string.Empty : $" • {ResultMessage}");
}

public sealed class CyberApiClient : IDisposable
{
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);
    private static readonly TimeSpan ProbeTimeout = TimeSpan.FromSeconds(4);
    private readonly HttpClient _http = new();
    private readonly HttpClient _uploadHttp = new();
    private string? _accessToken;

    public CyberApiClient(string serverUrl)
        : this(
            Uri.TryCreate(serverUrl.TrimEnd('/') + "/", UriKind.Absolute, out var address) &&
            (address.Scheme == Uri.UriSchemeHttp || address.Scheme == Uri.UriSchemeHttps)
                ? address
                : throw new ArgumentException("Enter a valid HTTP or HTTPS server address.", nameof(serverUrl)))
    {
    }

    public CyberApiClient(Uri serverAddress)
    {
        if (!serverAddress.IsAbsoluteUri ||
            (serverAddress.Scheme != Uri.UriSchemeHttp && serverAddress.Scheme != Uri.UriSchemeHttps))
            throw new ArgumentException("Enter a valid HTTP or HTTPS server address.", nameof(serverAddress));

        ServerUrl = serverAddress;
        _http.BaseAddress = serverAddress;
        _http.Timeout = TimeSpan.FromSeconds(12);
        _uploadHttp.BaseAddress = serverAddress;
        _uploadHttp.Timeout = TimeSpan.FromHours(3);
    }

    /// <summary>The address this client is bound to, after the Manager resolved the scheme.</summary>
    public Uri ServerUrl { get; }

    /// <summary>
    /// Asks the server whether it is there and speaking this scheme, before any credentials are sent.
    /// /health/live is anonymous, so a probe never depends on an account.
    /// </summary>
    public async Task ProbeAsync(CancellationToken cancellationToken = default)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(ProbeTimeout);
        using var response = await _http.GetAsync("health/live", timeout.Token);
        if (!response.IsSuccessStatusCode)
        {
            throw new HttpRequestException(
                $"The server answered HTTP {(int)response.StatusCode} on /health/live.",
                null,
                response.StatusCode);
        }
    }

    public async Task BootstrapOwnerAsync(
        string bootstrapSecret,
        string userName,
        string displayName,
        string password,
        CancellationToken cancellationToken = default)
    {
        using var response = await _http.PostAsJsonAsync(
            "api/v1/auth/bootstrap",
            new { bootstrapSecret, userName, displayName, password },
            JsonOptions,
            cancellationToken);

        if (response.IsSuccessStatusCode)
            return;

        var message = response.StatusCode switch
        {
            System.Net.HttpStatusCode.Unauthorized => "The one-time setup secret is incorrect.",
            System.Net.HttpStatusCode.Forbidden => "Owner setup must be completed from the server's secure setup flow.",
            System.Net.HttpStatusCode.Conflict => "An owner account has already been created.",
            System.Net.HttpStatusCode.BadRequest => "Check the username, display name, and password. Passwords must contain at least 12 characters.",
            System.Net.HttpStatusCode.ServiceUnavailable => "The server has no bootstrap secret configured. Set GameDesk__Cyber__BootstrapSecret on the server first.",
            _ => $"Owner setup failed (HTTP {(int)response.StatusCode})."
        };

        throw new InvalidOperationException(message);
    }

    public async Task<ManagerLogin> LoginAsync(
        string userName,
        string password,
        CancellationToken cancellationToken = default)
    {
        using var response = await _http.PostAsJsonAsync(
            "api/v1/auth/login",
            new { userName, password },
            JsonOptions,
            cancellationToken);

        await EnsureSuccessAsync(response, cancellationToken);
        var result = await response.Content.ReadFromJsonAsync<ManagerLogin>(JsonOptions, cancellationToken);
        if (result is null || string.IsNullOrWhiteSpace(result.AccessToken))
            throw new InvalidOperationException("The server returned an invalid login response.");

        _accessToken = result.AccessToken;
        return result;
    }

    public void SetAccessToken(string accessToken)
    {
        _accessToken = string.IsNullOrWhiteSpace(accessToken)
            ? throw new ArgumentException("Access token is empty.", nameof(accessToken))
            : accessToken;
    }

    public Task<ManagerIdentity> GetIdentityAsync(CancellationToken cancellationToken = default) =>
        GetAuthorizedAsync<ManagerIdentity>("api/v1/auth/me", cancellationToken);

    public Task<IReadOnlyList<DeviceSummary>> GetDevicesAsync(CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<DeviceSummary>("api/v1/devices", cancellationToken);

    public Task<PairingInvitation> CreatePairingInvitationAsync(CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<PairingInvitation>("api/v1/devices/pairing-invitations", new { }, cancellationToken);

    public Task<DeviceMaintenanceResult> SetDeviceMaintenanceAsync(
        Guid deviceId,
        bool enabled,
        CancellationToken cancellationToken = default) =>
        SendAuthorizedAsync<DeviceMaintenanceResult>(
            HttpMethod.Put,
            $"api/v1/devices/{deviceId:D}/maintenance",
            new { enabled },
            cancellationToken);

    public Task<DeviceCleanupOverrideResult> OverrideSessionCleanupAsync(
        Guid deviceId,
        string reason,
        bool profileDeletionVerified,
        CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<DeviceCleanupOverrideResult>(
            $"api/v1/devices/{deviceId:D}/session-cleanup/override",
            new { reason, profileDeletionVerified },
            cancellationToken);

    public Task<IReadOnlyList<CyberDeviceCommandView>> GetRecentDeviceCommandsAsync(
        Guid deviceId,
        CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<CyberDeviceCommandView>(
            $"api/v1/devices/{deviceId:D}/commands",
            cancellationToken);

    public Task<CyberDeviceCommandView> QueueDeviceCommandAsync(
        Guid deviceId,
        string commandType,
        CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<CyberDeviceCommandView>(
            $"api/v1/devices/{deviceId:D}/commands",
            new { commandType, idempotencyKey = Guid.NewGuid() },
            cancellationToken);

    public Task<IReadOnlyList<CyberGameCatalogItem>> GetGamesAsync(
        CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<CyberGameCatalogItem>("api/v1/games", cancellationToken);

    public Task<CyberGameCatalogItem> CreateGameAsync(
        string name,
        string description,
        string category,
        int sortOrder,
        bool isEnabled,
        CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<CyberGameCatalogItem>(
            "api/v1/games",
            new { name, description, category, sortOrder, isEnabled },
            cancellationToken);

    public Task<CyberGameCatalogItem> UpdateGameAsync(
        Guid gameId,
        string name,
        string description,
        string category,
        int sortOrder,
        bool isEnabled,
        CancellationToken cancellationToken = default) =>
        SendAuthorizedAsync<CyberGameCatalogItem>(
            HttpMethod.Put,
            $"api/v1/games/{gameId:D}",
            new { name, description, category, sortOrder, isEnabled },
            cancellationToken);

    public Task<IReadOnlyList<CyberGameReleaseView>> GetGameReleasesAsync(
        Guid gameId,
        CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<CyberGameReleaseView>(
            $"api/v1/games/{gameId:D}/releases",
            cancellationToken);

    public Task<IReadOnlyList<CyberGameDeploymentView>> GetGameDeploymentsAsync(
        Guid gameId,
        CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<CyberGameDeploymentView>(
            $"api/v1/games/{gameId:D}/deployments",
            cancellationToken);

    public async Task<CyberGameReleaseView> UploadGameReleaseAsync(
        Guid gameId,
        string version,
        string channel,
        string packagePath,
        CancellationToken cancellationToken = default)
    {
        if (!File.Exists(packagePath))
            throw new FileNotFoundException("The selected game package was not found.", packagePath);

        using var request = AuthorizedRequest(
            HttpMethod.Post, $"api/v1/games/{gameId:D}/releases");
        using var multipart = new MultipartFormDataContent();
        multipart.Add(new StringContent(version), "version");
        multipart.Add(new StringContent(channel), "channel");

        await using var file = File.OpenRead(packagePath);
        using var fileContent = new StreamContent(file, 128 * 1024);
        fileContent.Headers.ContentType = new MediaTypeHeaderValue("application/zip");
        multipart.Add(fileContent, "package", Path.GetFileName(packagePath));
        request.Content = multipart;

        using var response = await _uploadHttp.SendAsync(
            request, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
        return await response.Content.ReadFromJsonAsync<CyberGameReleaseView>(
            JsonOptions, cancellationToken)
            ?? throw new InvalidOperationException("The server returned an empty game release response.");
    }

    public Task<List<CyberGameDeploymentView>> DeployGameReleaseAsync(
        Guid gameId,
        Guid releaseId,
        IReadOnlyList<Guid>? deviceIds = null,
        CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<List<CyberGameDeploymentView>>(
            $"api/v1/games/{gameId:D}/releases/{releaseId:D}/deploy",
            new { deviceIds = deviceIds ?? Array.Empty<Guid>() },
            cancellationToken);

    public Task<IReadOnlyList<CyberGameInstallationView>> GetDeviceGameInstallationsAsync(
        Guid deviceId,
        CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<CyberGameInstallationView>(
            $"api/v1/devices/{deviceId:D}/games/installations",
            cancellationToken);

    public Task<CyberGameInstallationView> SaveGameInstallationAsync(
        Guid deviceId,
        Guid gameId,
        string executablePath,
        string? workingDirectory,
        string? arguments,
        bool isEnabled,
        bool customerDataIsolationVerified,
        string customerDataReviewNotes,
        CancellationToken cancellationToken = default) =>
        SendAuthorizedAsync<CyberGameInstallationView>(
            HttpMethod.Put,
            $"api/v1/devices/{deviceId:D}/games/{gameId:D}/installation",
            new { executablePath, workingDirectory, arguments, isEnabled, customerDataIsolationVerified, customerDataReviewNotes },
            cancellationToken);

    public Task<CyberPricing> GetPricingAsync(CancellationToken cancellationToken = default) =>
        GetAuthorizedAsync<CyberPricing>("api/v1/settings/pricing", cancellationToken);

    public Task<CyberPricing> UpdatePricingAsync(
        long hourlyRateMinor,
        long minimumChargeMinor,
        long roundingBucketMilliseconds,
        string roundingMode,
        CancellationToken cancellationToken = default) =>
        SendAuthorizedAsync<CyberPricing>(
            HttpMethod.Put,
            "api/v1/settings/pricing",
            new { hourlyRateMinor, minimumChargeMinor, roundingBucketMilliseconds, roundingMode },
            cancellationToken);

    public Task<IReadOnlyList<CyberCustomerSummary>> GetCustomersAsync(CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<CyberCustomerSummary>("api/v1/customers", cancellationToken);

    public Task<CyberCustomerHistory> GetCustomerHistoryAsync(Guid customerId, CancellationToken cancellationToken = default) =>
        GetAuthorizedAsync<CyberCustomerHistory>($"api/v1/customers/{customerId:D}", cancellationToken);

    public Task<IReadOnlyList<CyberSessionSummary>> GetOpenSessionsAsync(
        CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<CyberSessionSummary>("api/v1/sessions/open", cancellationToken);

    public Task<IReadOnlyList<CyberCompletedSession>> GetCompletedSessionsAsync(
        CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<CyberCompletedSession>("api/v1/sessions/completed", cancellationToken);

    public Task<CyberShift> GetCurrentShiftAsync(CancellationToken cancellationToken = default) =>
        GetAuthorizedAsync<CyberShift>("api/v1/shifts/current", cancellationToken);

    public Task<CyberShift> OpenShiftAsync(long openingFloatMinor, CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<CyberShift>(
            "api/v1/shifts/open", new { openingFloatMinor }, cancellationToken);

    public Task<CyberShift> CloseShiftAsync(long countedCashMinor, CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<CyberShift>(
            "api/v1/shifts/close", new { countedCashMinor }, cancellationToken);

    public Task<CyberInvoice> CheckoutSessionAsync(
        Guid sessionId, string paymentMethod, long receivedMinor, Guid idempotencyKey,
        CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<CyberInvoice>(
            $"api/v1/sessions/{sessionId:D}/checkout",
            new { paymentMethod, receivedMinor, idempotencyKey },
            cancellationToken);

    public Task<CyberInvoice> GetInvoiceAsync(
        string invoiceNumber, CancellationToken cancellationToken = default) =>
        GetAuthorizedAsync<CyberInvoice>(
            $"api/v1/invoices/{Uri.EscapeDataString(invoiceNumber)}", cancellationToken);

    public Task<IReadOnlyList<CyberInvoice>> GetInvoicesAsync(CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<CyberInvoice>("api/v1/invoices", cancellationToken);

    public Task<CyberInvoice> RefundInvoiceAsync(
        string invoiceNumber, string reason, CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<CyberInvoice>(
            $"api/v1/invoices/{Uri.EscapeDataString(invoiceNumber)}/refund",
            new { reason }, cancellationToken);

    public Task<CyberInvoice> CancelInvoiceAsync(
        string invoiceNumber, string reason, CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<CyberInvoice>(
            $"api/v1/invoices/{Uri.EscapeDataString(invoiceNumber)}/cancel",
            new { reason }, cancellationToken);

    public Task<CyberExpense> AddExpenseAsync(
        string description, string paymentMethod, long amountMinor,
        CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<CyberExpense>(
            "api/v1/expenses", new { description, paymentMethod, amountMinor }, cancellationToken);

    public Task<CyberDailyReport> GetDailyReportAsync(
        DateOnly date, CancellationToken cancellationToken = default) =>
        GetAuthorizedAsync<CyberDailyReport>(
            $"api/v1/reports/day?date={date:yyyy-MM-dd}", cancellationToken);

    public Task<CyberPeriodReport> GetPeriodReportAsync(
        DateOnly fromDate, DateOnly toDate, CancellationToken cancellationToken = default) =>
        GetAuthorizedAsync<CyberPeriodReport>(
            $"api/v1/reports/period?fromDate={fromDate:yyyy-MM-dd}&toDate={toDate:yyyy-MM-dd}",
            cancellationToken);

    public Task<IReadOnlyList<CyberManagedUser>> GetManagedUsersAsync(
        CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<CyberManagedUser>("api/v1/users", cancellationToken);

    public Task<IReadOnlyList<CyberAuditEntry>> GetAuditEntriesAsync(
        int take = 100, CancellationToken cancellationToken = default) =>
        GetAuthorizedListAsync<CyberAuditEntry>($"api/v1/audit?take={Math.Clamp(take, 1, 250)}", cancellationToken);

    public Task<CyberManagedUser> CreateManagedUserAsync(
        string userName, string displayName, string password, string role,
        CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<CyberManagedUser>(
            "api/v1/users", new { userName, displayName, password, role }, cancellationToken);

    public Task<CyberManagedUser> UpdateManagedUserAsync(
        Guid userId, string displayName, string role, bool isEnabled,
        CancellationToken cancellationToken = default) =>
        SendAuthorizedAsync<CyberManagedUser>(
            HttpMethod.Put, $"api/v1/users/{userId:D}",
            new { displayName, role, isEnabled }, cancellationToken);

    public Task ResetManagedUserPasswordAsync(
        Guid userId, string newPassword, CancellationToken cancellationToken = default) =>
        PostAuthorizedNoContentAsync(
            $"api/v1/users/{userId:D}/password", new { newPassword }, cancellationToken);

    public Task<CyberSessionSummary> StartSessionAsync(
        Guid deviceId,
        string? customerName,
        string? customerPhoneNumber,
        long? plannedDurationMilliseconds,
        CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<CyberSessionSummary>(
            "api/v1/sessions/start",
            new
            {
                deviceId,
                customerName,
                customerPhoneNumber,
                plannedDurationMilliseconds,
                idempotencyKey = Guid.NewGuid()
            },
            cancellationToken);

    public Task<CyberSessionSummary> ExtendSessionAsync(
        Guid sessionId,
        int additionalMinutes,
        CancellationToken cancellationToken = default) =>
        PostAuthorizedAsync<CyberSessionSummary>(
            $"api/v1/sessions/{sessionId:D}/extend",
            new { additionalMinutes, idempotencyKey = Guid.NewGuid() },
            cancellationToken);

    public Task<CyberSessionSummary> PauseSessionAsync(
        Guid sessionId,
        CancellationToken cancellationToken = default) =>
        SessionActionAsync(sessionId, "pause", cancellationToken);

    public Task<CyberSessionSummary> ResumeSessionAsync(
        Guid sessionId,
        CancellationToken cancellationToken = default) =>
        SessionActionAsync(sessionId, "resume", cancellationToken);

    public Task<CyberSessionSummary> EndSessionAsync(
        Guid sessionId,
        CancellationToken cancellationToken = default) =>
        SessionActionAsync(sessionId, "end", cancellationToken);

    public async Task LogoutAsync(CancellationToken cancellationToken = default)
    {
        using var request = AuthorizedRequest(HttpMethod.Post, "api/v1/auth/logout");
        using var response = await _http.SendAsync(request, cancellationToken);
        if (!response.IsSuccessStatusCode && response.StatusCode != System.Net.HttpStatusCode.Unauthorized)
            await EnsureSuccessAsync(response, cancellationToken);
        _accessToken = null;
    }

    private Task<CyberSessionSummary> SessionActionAsync(
        Guid sessionId,
        string action,
        CancellationToken cancellationToken) =>
        PostAuthorizedAsync<CyberSessionSummary>(
            $"api/v1/sessions/{sessionId:D}/{action}",
            new { idempotencyKey = Guid.NewGuid() },
            cancellationToken);

    private async Task<T> GetAuthorizedAsync<T>(string path, CancellationToken cancellationToken)
    {
        using var request = AuthorizedRequest(HttpMethod.Get, path);
        using var response = await _http.SendAsync(request, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
        return await response.Content.ReadFromJsonAsync<T>(JsonOptions, cancellationToken)
            ?? throw new InvalidOperationException("The server returned an empty response.");
    }

    private async Task<IReadOnlyList<T>> GetAuthorizedListAsync<T>(
        string path,
        CancellationToken cancellationToken)
    {
        using var request = AuthorizedRequest(HttpMethod.Get, path);
        using var response = await _http.SendAsync(request, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
        return await response.Content.ReadFromJsonAsync<List<T>>(JsonOptions, cancellationToken)
            ?? [];
    }

    private async Task<T> PostAuthorizedAsync<T>(
        string path,
        object body,
        CancellationToken cancellationToken) =>
        await SendAuthorizedAsync<T>(HttpMethod.Post, path, body, cancellationToken);

    private async Task PostAuthorizedNoContentAsync(
        string path,
        object body,
        CancellationToken cancellationToken)
    {
        using var request = AuthorizedRequest(HttpMethod.Post, path);
        request.Content = JsonContent.Create(body, options: JsonOptions);
        using var response = await _http.SendAsync(request, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
    }

    private async Task<T> SendAuthorizedAsync<T>(
        HttpMethod method,
        string path,
        object body,
        CancellationToken cancellationToken)
    {
        using var request = AuthorizedRequest(method, path);
        request.Content = JsonContent.Create(body, options: JsonOptions);
        using var response = await _http.SendAsync(request, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
        return await response.Content.ReadFromJsonAsync<T>(JsonOptions, cancellationToken)
            ?? throw new InvalidOperationException("The server returned an empty response.");
    }

    private static async Task EnsureSuccessAsync(
        HttpResponseMessage response,
        CancellationToken cancellationToken)
    {
        if (response.IsSuccessStatusCode)
            return;

        string? code = null;
        string? detail = null;
        var body = await response.Content.ReadAsStringAsync(cancellationToken);
        if (!string.IsNullOrWhiteSpace(body))
        {
            try
            {
                using var document = JsonDocument.Parse(body);
                if (document.RootElement.ValueKind == JsonValueKind.Object)
                {
                    foreach (var key in new[] { "error", "title", "detail" })
                    {
                        if (!TryReadString(document.RootElement, key, out var text))
                            continue;

                        // The Server answers with a machine code for state conflicts and with a
                        // human sentence for business-rule failures. Keep them apart.
                        if (key == "error" && IsMachineCode(text))
                        {
                            code ??= text;
                            continue;
                        }

                        detail ??= text;
                    }
                }
            }
            catch (JsonException)
            {
                // Do not echo arbitrary HTML or non-JSON response bodies.
            }
        }

        throw new CyberApiException(
            response.StatusCode,
            code,
            detail,
            response.Headers.RetryAfter?.ToString(),
            response.RequestMessage?.RequestUri?.AbsolutePath);
    }

    private static bool TryReadString(JsonElement root, string name, out string value)
    {
        if (root.TryGetProperty(name, out var element) && element.ValueKind == JsonValueKind.String &&
            !string.IsNullOrWhiteSpace(element.GetString()))
        {
            value = element.GetString()!;
            return true;
        }

        value = string.Empty;
        return false;
    }

    private static bool IsMachineCode(string value) =>
        value.Length is > 2 and <= 64 &&
        value.Contains('-') &&
        value.All(character => character is >= 'a' and <= 'z' or >= '0' and <= '9' or '-');

    private HttpRequestMessage AuthorizedRequest(HttpMethod method, string path)
    {
        if (string.IsNullOrWhiteSpace(_accessToken))
            throw new InvalidOperationException("Sign in is required.");

        var request = new HttpRequestMessage(method, path);
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", _accessToken);
        return request;
    }

    public void Dispose()
    {
        _http.Dispose();
        _uploadHttp.Dispose();
    }
}

/// <summary>
/// A failed Server call. Carries the machine code and the Server's own text so the Manager can show
/// an Arabic sentence to the operator while the technical detail goes to the log.
/// </summary>
public sealed class CyberApiException : HttpRequestException
{
    public CyberApiException(
        HttpStatusCode statusCode,
        string? code,
        string? detail,
        string? retryAfter,
        string? requestPath = null)
        : base(Describe(statusCode, code, detail, retryAfter), null, statusCode)
    {
        Code = code;
        Detail = detail;
        RetryAfter = retryAfter;
        RequestPath = requestPath;
    }

    public string? Code { get; }

    public string? Detail { get; }

    public string? RetryAfter { get; }

    public string? RequestPath { get; }

    private static string Describe(HttpStatusCode statusCode, string? code, string? detail, string? retryAfter)
    {
        var text = $"GameDesk Cyber API returned HTTP {(int)statusCode} ({statusCode}).";
        if (!string.IsNullOrWhiteSpace(code))
            text += $" code={code}.";
        if (!string.IsNullOrWhiteSpace(detail))
            text += " " + (detail.Length > 240 ? detail[..240] : detail);
        if (!string.IsNullOrWhiteSpace(retryAfter))
            text += $" Retry after {retryAfter}.";
        return text;
    }
}
