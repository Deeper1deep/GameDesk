using System.Net.Http;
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
    long? FreeDiskBytes);

public sealed record PairingInvitation(string Code, DateTimeOffset ExpiresAtUtc);

public sealed class CyberApiClient : IDisposable
{
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);
    private readonly HttpClient _http = new();
    private string? _accessToken;

    public CyberApiClient(string serverUrl)
    {
        if (!Uri.TryCreate(serverUrl.TrimEnd('/') + "/", UriKind.Absolute, out var address) ||
            (address.Scheme != Uri.UriSchemeHttp && address.Scheme != Uri.UriSchemeHttps))
            throw new ArgumentException("Enter a valid HTTP or HTTPS server address.", nameof(serverUrl));

        _http.BaseAddress = address;
        _http.Timeout = TimeSpan.FromSeconds(12);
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

        response.EnsureSuccessStatusCode();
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

    public async Task<ManagerIdentity> GetIdentityAsync(CancellationToken cancellationToken = default)
    {
        using var request = AuthorizedRequest(HttpMethod.Get, "api/v1/auth/me");
        using var response = await _http.SendAsync(request, cancellationToken);
        response.EnsureSuccessStatusCode();
        return await response.Content.ReadFromJsonAsync<ManagerIdentity>(JsonOptions, cancellationToken)
            ?? throw new InvalidOperationException("The server returned an empty identity.");
    }

    public async Task<IReadOnlyList<DeviceSummary>> GetDevicesAsync(CancellationToken cancellationToken = default)
    {
        using var request = AuthorizedRequest(HttpMethod.Get, "api/v1/devices");
        using var response = await _http.SendAsync(request, cancellationToken);
        response.EnsureSuccessStatusCode();
        return await response.Content.ReadFromJsonAsync<List<DeviceSummary>>(JsonOptions, cancellationToken)
            ?? [];
    }

    public async Task<PairingInvitation> CreatePairingInvitationAsync(CancellationToken cancellationToken = default)
    {
        using var request = AuthorizedRequest(HttpMethod.Post, "api/v1/devices/pairing-invitations");
        request.Content = JsonContent.Create(new { });
        using var response = await _http.SendAsync(request, cancellationToken);
        response.EnsureSuccessStatusCode();
        return await response.Content.ReadFromJsonAsync<PairingInvitation>(JsonOptions, cancellationToken)
            ?? throw new InvalidOperationException("The server returned an empty pairing invitation.");
    }

    public async Task LogoutAsync(CancellationToken cancellationToken = default)
    {
        using var request = AuthorizedRequest(HttpMethod.Post, "api/v1/auth/logout");
        using var response = await _http.SendAsync(request, cancellationToken);
        if (!response.IsSuccessStatusCode && response.StatusCode != System.Net.HttpStatusCode.Unauthorized)
            response.EnsureSuccessStatusCode();
        _accessToken = null;
    }

    private HttpRequestMessage AuthorizedRequest(HttpMethod method, string path)
    {
        if (string.IsNullOrWhiteSpace(_accessToken))
            throw new InvalidOperationException("Sign in is required.");

        var request = new HttpRequestMessage(method, path);
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", _accessToken);
        return request;
    }

    public void Dispose() => _http.Dispose();
}