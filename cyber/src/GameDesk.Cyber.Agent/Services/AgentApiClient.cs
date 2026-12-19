using System.Net;
using System.IO;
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

public sealed record AgentSessionSnapshot(
    AgentSessionState? Session,
    bool CleanupRequired,
    long? ExtensionGraceRemainingMilliseconds = null);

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
    long? PlannedDurationMilliseconds,
    long? RemainingMilliseconds = null);

public sealed record AgentGameOption(
    Guid GameId,
    string Name,
    string Description,
    string Category);

public sealed record AgentGameFileManifestEntry(string RelativePath, long Length, string Sha256);

public sealed class GameDeploymentDownloadInterruptedException(string message, Exception innerException)
    : Exception(message, innerException)
{
}

public sealed record AgentGameDeployment(
    Guid DeploymentId,
    Guid GameId,
    string GameName,
    string Version,
    string PackageSha256,
    long PackageSizeBytes,
    int AttemptCount,
    string InstallRootPath,
    string ExecutablePath,
    IReadOnlyList<AgentGameFileManifestEntry> Files);

public sealed record AgentGameLaunchGrant(
    Guid GameId,
    Guid SessionId,
    string GameName,
    string ExecutablePath,
    string WorkingDirectory,
    string Arguments,
    bool CustomerDataIsolationVerified);

public sealed record DeviceHeartbeatRequest(
    bool HasActiveSession,
    double? CpuUsagePercent,
    long? MemoryUsedBytes,
    long? MemoryTotalBytes,
    long? FreeDiskBytes,
    string AgentVersion,
    string LauncherVersion);

public sealed record AgentCompatibilityRequest(string AgentVersion, string ApiVersion);

public sealed record AgentCompatibilityResult(
    bool Compatible,
    string AgentVersion,
    string AgentApiVersion,
    string ServerVersion,
    string ServerApiVersion);

public sealed class AgentApiClient(HttpClient http) : IDisposable
{
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);
    private readonly HttpClient downloadHttp = new();
    private readonly object configurationGate = new();

    public void ConfigureServer(Uri serverUri)
    {
        lock (configurationGate)
        {
            if (http.BaseAddress is not null)
            {
                if (http.BaseAddress != serverUri)
                    throw new InvalidOperationException("The GameDesk Cyber Agent API client was configured for another server.");
                return;
            }

            http.BaseAddress = serverUri;
            http.Timeout = TimeSpan.FromSeconds(30);

            if (downloadHttp.BaseAddress is not null && downloadHttp.BaseAddress != serverUri)
                throw new InvalidOperationException("The GameDesk Cyber download client was configured for another server.");

            downloadHttp.BaseAddress = serverUri;
            downloadHttp.Timeout = TimeSpan.FromHours(6);
        }
    }

    public async Task<AgentCompatibilityResult> NegotiateCompatibilityAsync(
        string agentVersion,
        string apiVersion,
        CancellationToken cancellationToken)
    {
        using var response = await http.PostAsJsonAsync(
            "api/v1/agent/compatibility",
            new AgentCompatibilityRequest(agentVersion, apiVersion),
            JsonOptions,
            cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);

        var result = await response.Content.ReadFromJsonAsync<AgentCompatibilityResult>(
            JsonOptions, cancellationToken)
            ?? throw new InvalidOperationException("The server returned an empty compatibility response.");
        if (!result.Compatible)
        {
            throw new InvalidOperationException(
                "The server did not confirm Agent/API compatibility. Update the Agent or install a compatible server.");
        }

        SetCompatibilityHeaders(http, agentVersion, apiVersion);
        SetCompatibilityHeaders(downloadHttp, agentVersion, apiVersion);
        return result;
    }

    private static void SetCompatibilityHeaders(HttpClient client, string agentVersion, string apiVersion)
    {
        client.DefaultRequestHeaders.Remove("X-GameDesk-Agent-Version");
        client.DefaultRequestHeaders.Remove("X-GameDesk-Api-Version");
        client.DefaultRequestHeaders.TryAddWithoutValidation("X-GameDesk-Agent-Version", agentVersion);
        client.DefaultRequestHeaders.TryAddWithoutValidation("X-GameDesk-Api-Version", apiVersion);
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

    public async Task<AgentSessionSnapshot> GetSessionSnapshotAsync(
        AgentIdentity identity,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(HttpMethod.Get, "api/v1/agent/session-state");
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
        return await response.Content.ReadFromJsonAsync<AgentSessionSnapshot>(
            JsonOptions, cancellationToken)
            ?? new AgentSessionSnapshot(null, false);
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

    public async Task<AgentGameDeployment?> GetNextGameDeploymentAsync(
        AgentIdentity identity,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(HttpMethod.Get, "api/v1/agent/deployments/next");
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        if (response.StatusCode == HttpStatusCode.NoContent)
            return null;

        await EnsureSuccessAsync(response, cancellationToken);
        return await response.Content.ReadFromJsonAsync<AgentGameDeployment>(
            JsonOptions, cancellationToken);
    }

    public async Task<bool> RenewGameDeploymentLeaseAsync(
        AgentIdentity identity,
        Guid deploymentId,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(
            HttpMethod.Post, $"api/v1/agent/deployments/{deploymentId:D}/lease");
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        if (response.StatusCode == HttpStatusCode.Conflict)
            return false;
        await EnsureSuccessAsync(response, cancellationToken);
        return true;
    }

    public async Task DownloadGameDeploymentPackageAsync(
        AgentIdentity identity,
        Guid deploymentId,
        string destinationPath,
        long expectedSize,
        CancellationToken cancellationToken)
    {
        var offset = File.Exists(destinationPath) ? new FileInfo(destinationPath).Length : 0;
        if (offset == expectedSize && expectedSize > 0)
            return;

        if (offset > expectedSize)
        {
            File.Delete(destinationPath);
            offset = 0;
        }

        using var message = new HttpRequestMessage(
            HttpMethod.Get, $"api/v1/agent/deployments/{deploymentId:D}/package");
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);
        if (offset > 0)
            message.Headers.Range = new RangeHeaderValue(offset, null);

        HttpResponseMessage received;
        try
        {
            received = await downloadHttp.SendAsync(
                message, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
        }
        catch (Exception exception) when (
            (exception is HttpRequestException or IOException or TaskCanceledException) &&
            !cancellationToken.IsCancellationRequested)
        {
            throw new GameDeploymentDownloadInterruptedException(
                "The Game Depot connection was interrupted before the package finished downloading.",
                exception);
        }

        using var response = received;
        await EnsureSuccessAsync(response, cancellationToken);

        var append = response.StatusCode == HttpStatusCode.PartialContent;
        if (append && response.Content.Headers.ContentRange?.From != offset)
            throw new InvalidDataException("The resumed Game Depot download returned an unexpected byte range.");

        if (!append)
            offset = 0;

        Directory.CreateDirectory(Path.GetDirectoryName(destinationPath)!);
        await using (var output = new FileStream(
            destinationPath,
            append ? FileMode.Append : FileMode.Create,
            FileAccess.Write,
            FileShare.None,
            128 * 1024,
            FileOptions.Asynchronous | FileOptions.SequentialScan))
        {
            try
            {
                await response.Content.CopyToAsync(output, cancellationToken);
                await output.FlushAsync(cancellationToken);
            }
            catch (Exception exception) when (
                (exception is HttpRequestException or IOException or TaskCanceledException) &&
                !cancellationToken.IsCancellationRequested)
            {
                throw new GameDeploymentDownloadInterruptedException(
                    "The Game Depot download was interrupted. Its partial file was kept for retry.",
                    exception);
            }
        }

        var actualSize = new FileInfo(destinationPath).Length;
        if (actualSize > expectedSize)
            throw new InvalidDataException("The downloaded Game Depot package is larger than expected.");
        if (actualSize != expectedSize)
            throw new GameDeploymentDownloadInterruptedException(
                "The Game Depot package download is incomplete. Its partial file can be resumed.",
                new IOException($"Expected {expectedSize} bytes but received {actualSize} bytes."));
    }

    public async Task CompleteGameDeploymentAsync(
        AgentIdentity identity,
        Guid deploymentId,
        bool succeeded,
        string? resultMessage,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(
            HttpMethod.Post, $"api/v1/agent/deployments/{deploymentId:D}/complete")
        {
            Content = JsonContent.Create(
                new { succeeded, resultMessage },
                options: JsonOptions)
        };
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
    }

    public async Task DeferGameDeploymentAsync(
        AgentIdentity identity,
        Guid deploymentId,
        string reason,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(
            HttpMethod.Post, $"api/v1/agent/deployments/{deploymentId:D}/defer")
        {
            Content = JsonContent.Create(
                new { succeeded = false, resultMessage = reason },
                options: JsonOptions)
        };
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
    }

    public async Task CompleteSessionCleanupAsync(
        AgentIdentity identity,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(
            HttpMethod.Post, "api/v1/agent/session-cleanup/complete");
        message.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", identity.DeviceCredential);

        using var response = await http.SendAsync(message, cancellationToken);
        await EnsureSuccessAsync(response, cancellationToken);
    }

    public async Task ReportSessionCleanupFailureAsync(
        AgentIdentity identity,
        string reason,
        CancellationToken cancellationToken)
    {
        using var message = new HttpRequestMessage(
            HttpMethod.Post, "api/v1/agent/session-cleanup/failure")
        {
            Content = JsonContent.Create(new { reason }, options: JsonOptions)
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
    public void Dispose()
    {
        downloadHttp.Dispose();
        http.Dispose();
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
                foreach (var key in new[] { "message", "error", "title", "detail" })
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