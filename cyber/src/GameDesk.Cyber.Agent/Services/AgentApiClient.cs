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
        response.EnsureSuccessStatusCode();

        return await response.Content.ReadFromJsonAsync<DeviceEnrollmentResult>(
            JsonOptions, cancellationToken)
            ?? throw new InvalidOperationException("The server returned an empty enrollment response.");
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
        response.EnsureSuccessStatusCode();
    }
}