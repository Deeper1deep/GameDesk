using System.Diagnostics;
using System.Runtime.InteropServices;
using GameDesk.Cyber.Agent.Models;
using Microsoft.Extensions.Options;

namespace GameDesk.Cyber.Agent.Services;

public sealed class AgentWorker(
    ILogger<AgentWorker> logger,
    IOptionsMonitor<AgentOptions> options,
    AgentApiClient api,
    AgentIdentityStore identityStore) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        var settings = options.CurrentValue;
        try
        {
            api.ConfigureServer(settings.GetServerUri());
        }
        catch (Exception exception)
        {
            logger.LogCritical(exception, "GameDesk Cyber Agent server configuration is invalid.");
            return;
        }

        AgentIdentity? identity;
        try
        {
            identity = identityStore.Load();
        }
        catch (Exception exception)
        {
            // Never silently replace a credential that cannot be decrypted. Doing so
            // could create a duplicate device identity or hide a service-account change.
            logger.LogCritical(exception, "The stored GameDesk Cyber device identity is unavailable; repair or re-pair this installation.");
            return;
        }

        var enrollmentAttempt = 0;
        while (identity is null && !stoppingToken.IsCancellationRequested)
        {
            var currentSettings = options.CurrentValue;
            if (string.IsNullOrWhiteSpace(currentSettings.PairingCode))
            {
                logger.LogWarning("No pairing code is configured. The Agent will wait for administrator configuration.");
                try
                {
                    await Task.Delay(TimeSpan.FromSeconds(30), stoppingToken);
                }
                catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
                {
                    return;
                }
                continue;
            }

            try
            {
                identity = await EnrollAsync(currentSettings, stoppingToken);
                enrollmentAttempt = 0;
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                return;
            }
            catch (Exception exception)
            {
                enrollmentAttempt++;
                var delay = RetryDelay(enrollmentAttempt);
                logger.LogWarning(
                    exception,
                    "GameDesk Cyber enrollment failed. A new attempt will run in {RetrySeconds} seconds.",
                    delay.TotalSeconds);
                try
                {
                    await Task.Delay(delay, stoppingToken);
                }
                catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
                {
                    return;
                }
            }
        }

        if (identity is null)
            return;

        logger.LogInformation(
            "GameDesk Cyber Agent enrolled as {DeviceCode}.",
            identity.DeviceCode);

        using var timer = new PeriodicTimer(TimeSpan.FromSeconds(settings.SafeHeartbeatSeconds));
        do
        {
            try
            {
                await api.SendHeartbeatAsync(identity, BuildHeartbeat(settings), stoppingToken);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                break;
            }
            catch (HttpRequestException exception)
            {
                logger.LogWarning(exception, "GameDesk Cyber Server is unreachable; next heartbeat will retry.");
            }
            catch (TaskCanceledException)
            {
                logger.LogWarning("GameDesk Cyber heartbeat timed out; next heartbeat will retry.");
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "GameDesk Cyber Agent heartbeat failed.");
            }
        }
        while (await timer.WaitForNextTickAsync(stoppingToken));
    }

    private async Task<AgentIdentity?> EnrollAsync(
        AgentOptions settings,
        CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(settings.PairingCode))
        {
            logger.LogError(
                "No paired device identity or first-run pairing code is configured. Agent will not send heartbeats.");
            return null;
        }

        var machineName = Environment.MachineName;
        var installId = identityStore.GetOrCreateInstallId();
        var displayName = string.IsNullOrWhiteSpace(settings.DisplayName)
            ? machineName
            : settings.DisplayName.Trim();

        var result = await api.EnrollAsync(
            new DeviceEnrollmentRequest(
                settings.PairingCode.Trim(),
                installId.ToString("D"),
                displayName,
                machineName,
                RuntimeInformation.OSDescription,
                settings.AgentVersion,
                settings.LauncherVersion),
            cancellationToken);

        var identity = new AgentIdentity(
            result.DeviceId,
            result.DeviceCode,
            result.DeviceCredential,
            result.EnrolledAtUtc);

        // Persist immediately. The raw credential is never written to logs or configuration.
        identityStore.Save(identity);
        logger.LogInformation("Device enrollment completed; the one-time pairing code is no longer needed.");
        return identity;
    }

    private static TimeSpan RetryDelay(int attempt)
    {
        var exponent = Math.Clamp(attempt, 0, 6);
        var seconds = Math.Min(60, Math.Pow(2, exponent));
        return TimeSpan.FromMilliseconds(seconds * 1_000 + Random.Shared.Next(0, 1_000));
    }

    private static DeviceHeartbeatRequest BuildHeartbeat(AgentOptions settings)
    {
        long? freeDiskBytes = null;
        try
        {
            var systemRoot = Path.GetPathRoot(Environment.SystemDirectory);
            if (!string.IsNullOrWhiteSpace(systemRoot))
            {
                var drive = new DriveInfo(systemRoot);
                if (drive.IsReady)
                    freeDiskBytes = drive.AvailableFreeSpace;
            }
        }
        catch (IOException)
        {
            // A missing/unavailable drive is represented as unavailable telemetry.
        }
        catch (UnauthorizedAccessException)
        {
            // Do not fail the heartbeat because a metric is not readable.
        }

        // CPU and physical memory measurements are deliberately omitted until a
        // Windows-specific implementation is validated on supported PC hardware.
        return new DeviceHeartbeatRequest(
            HasActiveSession: false,
            CpuUsagePercent: null,
            MemoryUsedBytes: null,
            MemoryTotalBytes: null,
            FreeDiskBytes: freeDiskBytes,
            AgentVersion: settings.AgentVersion,
            LauncherVersion: settings.LauncherVersion);
    }
}