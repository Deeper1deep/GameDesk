using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using GameDesk.Cyber.Agent.Models;

namespace GameDesk.Cyber.Agent.Services;

public sealed record DeviceEnrollmentRequest(
    string PairingCode,
    string DeviceCode,
    string DisplayName,
    string MachineName,
    string OperatingSystem,
    string AgentVersion,
    string LauncherVersion);

public sealed record DeviceEnrollmentResult(
    Guid DeviceId,
    string DeviceCode,
    string DeviceCredential,
    DateTimeOffset EnrolledAtUtc);

public sealed record AgentDeviceCommand(
    Guid CommandId,
    string CommandType,
    string PayloadJson,
    DateTimeOffset ExpiresAtUtc,
    int AttemptCount);

public sealed record AgentCommandCompletion(
    bool Succeeded,
    string ResultCode,
    string? ResultMessage);

public sealed record AgentSessionState(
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
    long? PlannedDurationMilliseconds);

public sealed record AgentGameOption(
    Guid GameId,
    string Name,
    string Description,
    string Category);

public sealed record AgentGameLaunchGrant(
    Guid GameId,
    Guid SessionId,
    string GameName,
    string ExecutablePath,
    string WorkingDirectory,
    string Arguments);

public sealed record DeviceHeartbeatRequest(
    bool HasActiveSession,
    double? CpuUsagePercent,
    long? MemoryUsedBytes,
    long? MemoryTotalBytes,
    long? FreeDiskBytes,
    string AgentVersion,
    string LauncherVersion);

public sealed class AgentApiClient(HttpClient http)
{
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);

    public void ConfigureServer(Uri serverUri)
    {
        http.BaseAddress = serverUri;
        http.Timeout = TimeSpan.FromSeconds(10);
    }

    public async Task<DeviceEnrollmentResult> EnrollAsync(
        DeviceEnrollmentRequest request,
        CancellationToken cancellationToken)
    {
        using var response = await http.PostAsJsonAsync(
            "api/v1/devices/enroll", request, JsonOptions, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);

        return await response.Content.ReadFromJsonAsync<DeviceEnrollmentResult>(
            JsonOptions, cancellationToken)
            ?? throw new InvalidOperationException("The server returned an empty enrollment response.");
    }

    public async Task<AgentSessionState?> GetSessionStateAsync(
        AgentIdentity identity,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(HttpMethod.Get, "api/v1/agent/session-state");
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
        return await response.Content.ReadFromJsonAsync<AgentSessionState>(
            JsonOptions, cancellationToken);
    }

    public async Task<IReadOnlyList<AgentGameOption>> GetAvailableGamesAsync(
        AgentIdentity identity,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(HttpMethod.Get, "api/v1/agent/games");
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
        return await response.Content.ReadFromJsonAsync<List<AgentGameOption>>(
            JsonOptions, cancellationToken) ?? [];
    }

    public async Task<AgentGameLaunchGrant> RequestGameLaunchAsync(
        AgentIdentity identity,
        Guid gameId,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(
            HttpMethod.Post, $"api/v1/agent/games/{gameId:D}/launch");
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
        return await response.Content.ReadFromJsonAsync<AgentGameLaunchGrant>(
            JsonOptions, cancellationToken)
            ?? throw new InvalidOperationException("The server returned an empty game launch grant.");
    }

    public async Task<AgentDeviceCommand?> GetNextCommandAsync(
        AgentIdentity identity,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(HttpMethod.Get, "api/v1/agent/commands/next");
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        if (response.StatusCode == HttpStatusCode.NoContent)
            return null;

        await EnsureSuccessAsync(response, cancellationToken);
        return await response.Content.ReadFromJsonAsync<AgentDeviceCommand>(
            JsonOptions, cancellationToken)
            ?? throw new InvalidOperationException("The server returned an empty command response.");
    }

    public async Task CompleteCommandAsync(
        AgentIdentity identity,
        Guid commandId,
        AgentCommandCompletion completion,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(
            HttpMethod.Post, $"api/v1/agent/commands/{commandId:D}/complete")
        {
            Content = JsonContent.Create(completion, options: JsonOptions)
        };
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
    }

    public async Task SendHeartbeatAsync(
        AgentIdentity identity,
        DeviceHeartbeatRequest request,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(HttpMethod.Post, "api/v1/devices/heartbeat")
        {
            Content = JsonContent.Create(request, options: JsonOptions)
        };
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
    }
    private static async Task EnsureSuccessAsync(
        HttpResponseMessage response,
        CancellationToken cancellationToken)
    {
        if (response.IsSuccessStatusCode)
            return;

        string? detail = null;
        var body = await response.Content.ReadAsStringAsync(cancellationToken);
        if (!string.IsNullOrWhiteSpace(body))
        {
            try
            {
                using var document = JsonDocument.Parse(body);
                foreach (var key in new[] { "error", "title", "detail" })
                {
                    if (document.RootElement.TryGetProperty(key, out var value) &&
                        value.ValueKind == JsonValueKind.String)
                    {
                        detail = value.GetString();
                        if (!string.IsNullOrWhiteSpace(detail))
                            break;
                    }
                }
            }
            catch (JsonException)
            {
                // Do not echo arbitrary HTML or non-JSON response bodies.
            }
        }

        var message = $"GameDesk Cyber API returned HTTP {(int)response.StatusCode} ({response.StatusCode}).";
        if (!string.IsNullOrWhiteSpace(detail))
            message += " " + (detail.Length > 240 ? detail[..240] : detail);

        var retryAfter = response.Headers.RetryAfter?.ToString();
        if (!string.IsNullOrWhiteSpace(retryAfter))
            message += $" Retry after {retryAfter}.";

        throw new HttpRequestException(message, null, response.StatusCode);
    }
}