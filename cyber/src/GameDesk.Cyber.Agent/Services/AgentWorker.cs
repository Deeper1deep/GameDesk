using System.Diagnostics;
using System.Runtime.InteropServices;
using GameDesk.Cyber.Agent.Models;
using Microsoft.Extensions.Options;

namespace GameDesk.Cyber.Agent.Services;

public sealed class AgentWorker(
    ILogger<AgentWorker> logger,
    IOptionsMonitor<AgentOptions> options,
    AgentApiClient api,
    AgentIdentityStore identityStore,
    LauncherStateStore launcherState,
    SessionWorkspaceCleaner sessionWorkspaceCleaner,
    DisposableCustomerSessionRunner customerSessionRunner) : BackgroundService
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

        // A prior Agent process may have been terminated before its normal
        // session-disposal path ran. Recover only accounts carrying the exact
        // GameDesk marker, and never remove a profile Windows still reports loaded.
        try
        {
            var recoveredProfiles = await customerSessionRunner.RecoverAbandonedCustomerProfilesAsync(stoppingToken);
            if (recoveredProfiles > 0)
                logger.LogWarning("Recovered {Count} abandoned GameDesk customer account(s) at Agent startup.", recoveredProfiles);
        }
        catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
        {
            return;
        }
        catch (Exception exception)
        {
            // Keep the Agent online; the periodic retry below will try again
            // after Windows finishes releasing any profile left by a crash.
            logger.LogError(exception, "Startup recovery of abandoned GameDesk customer profiles failed.");
        }

        await Task.WhenAll(
            RunHeartbeatLoopAsync(identity, options, stoppingToken),
            RunCommandLoopAsync(identity, options, stoppingToken),
            RunSessionStateLoopAsync(identity, launcherState, customerSessionRunner, stoppingToken));
    }

    private async Task RunHeartbeatLoopAsync(
        AgentIdentity identity,
        IOptionsMonitor<AgentOptions> currentOptions,
        CancellationToken cancellationToken)
    {
        using var timer = new PeriodicTimer(
            TimeSpan.FromSeconds(currentOptions.CurrentValue.SafeHeartbeatSeconds));

        do
        {
            try
            {
                await api.SendHeartbeatAsync(
                    identity,
                    BuildHeartbeat(currentOptions.CurrentValue),
                    cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception, "GameDesk Cyber heartbeat failed; it will retry.");
            }
        }
        while (await timer.WaitForNextTickAsync(cancellationToken));
    }

    private async Task RunSessionStateLoopAsync(
        AgentIdentity identity,
        LauncherStateStore stateStore,
        DisposableCustomerSessionRunner customerSessionRunner,
        CancellationToken cancellationToken)
    {
        bool? previousSessionActive = null;
        var cleanupPending = false;
        var lastOrphanRecoveryUtc = DateTimeOffset.UtcNow;

        while (!cancellationToken.IsCancellationRequested)
        {
            try
            {
                var sessionSnapshot = await api.GetSessionSnapshotAsync(identity, cancellationToken);
                var session = sessionSnapshot.Session;
                if (sessionSnapshot.CleanupRequired)
                    cleanupPending = true;

                var games = session is not null &&
                            string.Equals(session.Status, "Running", StringComparison.OrdinalIgnoreCase)
                    ? await api.GetAvailableGamesAsync(identity, cancellationToken)
                    : [];
                var sessionRunning = session is not null &&
                    string.Equals(session.Status, "Running", StringComparison.OrdinalIgnoreCase);
                var sessionActive = session is not null &&
                    (sessionRunning ||
                     string.Equals(session.Status, "Paused", StringComparison.OrdinalIgnoreCase));

                if (previousSessionActive is null && !sessionActive ||
                    previousSessionActive == true && !sessionActive)
                    cleanupPending = true;

                previousSessionActive = sessionActive;
                if (sessionActive)
                    sessionWorkspaceCleaner.EnsureWorkspace(identity.DeviceId);

                stateStore.Update(session, games, DateTimeOffset.UtcNow);

                // Retry recovery while the PC is idle. A profile that was still
                // marked Loaded during the startup pass may become safe to remove
                // after Windows completes logoff/unload.
                if (!sessionActive && DateTimeOffset.UtcNow - lastOrphanRecoveryUtc >= TimeSpan.FromMinutes(1))
                {
                    lastOrphanRecoveryUtc = DateTimeOffset.UtcNow;
                    try
                    {
                        var recoveredProfiles = await customerSessionRunner.RecoverAbandonedCustomerProfilesAsync(cancellationToken);
                        if (recoveredProfiles > 0)
                            logger.LogWarning("Recovered {Count} abandoned GameDesk customer account(s).", recoveredProfiles);
                    }
                    catch (Exception recoveryException) when (recoveryException is not OperationCanceledException)
                    {
                        logger.LogWarning(recoveryException, "Periodic recovery of abandoned GameDesk customer profiles failed.");
                    }
                }

                // A paused session may keep its temporary profile so the same customer
                // can resume, but no game process may remain active while paused.
                if (!sessionRunning && customerSessionRunner.IsGameRunning)
                    await customerSessionRunner.StopGameAsync(cancellationToken);

                if (!sessionActive && (cleanupPending || customerSessionRunner.HasCustomerProfile))
                {
                    // The Agent owns the game Job Object and profile token, so it can
                    // terminate the full process tree before unloading and deleting the
                    // customer's disposable Windows profile.
                    try
                    {
                        await customerSessionRunner.EndCurrentSessionAsync(cancellationToken);
                        if (cleanupPending)
                        {
                            await sessionWorkspaceCleaner.ClearAsync(identity.DeviceId, cancellationToken);
                            await api.CompleteSessionCleanupAsync(identity, cancellationToken);
                            cleanupPending = false;
                        }
                    }
                    catch (Exception cleanupException) when (cleanupException is not OperationCanceledException)
                    {
                        logger.LogError(cleanupException, "Disposable customer cleanup failed.");
                        await ReportCleanupFailureAsync(identity, cleanupException);
                    }
                }
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception, "Could not refresh the local GameDesk Launcher session state.");
                // Fail closed during a server outage: stop the process tree and
                // remove customer-local data rather than retaining a profile whose
                // paid-session status can no longer be validated. If the server
                // later confirms the session is still active, a fresh profile can
                // be created for the next launch.
                var customerSessionEnded = false;
                try
                {
                    await customerSessionRunner.EndCurrentSessionAsync(CancellationToken.None);
                    customerSessionEnded = true;
                }
                catch (Exception cleanupException)
                {
                    logger.LogError(
                        cleanupException,
                        "The disposable customer process/profile could not be fully cleaned after session-state validation failed.");
                    await ReportCleanupFailureAsync(identity, cleanupException);
                }

                // Never remove the workspace while a process or loaded profile
                // may still be using it. Leave it in place for a later safe retry.
                if (customerSessionEnded)
                {
                    try
                    {
                        await sessionWorkspaceCleaner.ClearAsync(identity.DeviceId, CancellationToken.None);
                    }
                    catch (Exception workspaceException)
                    {
                        logger.LogError(
                            workspaceException,
                            "The customer session workspace could not be cleared after session-state validation failed.");
                    }
                }
            }

            try
            {
                await Task.Delay(TimeSpan.FromSeconds(3), cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
        }
    }

    private async Task ReportCleanupFailureAsync(AgentIdentity identity, Exception exception)
    {
        var reason = $"{exception.GetType().Name}: {exception.Message}";
        if (reason.Length > 1000)
            reason = reason[..1000];

        try
        {
            await api.ReportSessionCleanupFailureAsync(identity, reason, CancellationToken.None);
        }
        catch (Exception reportException)
        {
            logger.LogWarning(
                reportException,
                "The Agent could not report its session-cleanup failure to the server.");
        }
    }

    private async Task RunCommandLoopAsync(
        AgentIdentity identity,
        IOptionsMonitor<AgentOptions> currentOptions,
        CancellationToken cancellationToken)
    {
        while (!cancellationToken.IsCancellationRequested)
        {
            try
            {
                var command = await api.GetNextCommandAsync(identity, cancellationToken);
                if (command is not null)
                {
                    if (string.Equals(command.CommandType, "RequestHealth", StringComparison.OrdinalIgnoreCase))
                    {
                        await api.SendHeartbeatAsync(
                            identity,
                            BuildHeartbeat(currentOptions.CurrentValue),
                            cancellationToken);
                    }

                    var completion = ExecuteCommand(command);
                    await api.CompleteCommandAsync(
                        identity, command.CommandId, completion, cancellationToken);

                    logger.LogInformation(
                        "Cyber command {CommandId} completed with {ResultCode}.",
                        command.CommandId,
                        completion.ResultCode);
                }
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception, "GameDesk Cyber command polling or execution failed; it will retry.");
            }

            try
            {
                await Task.Delay(TimeSpan.FromSeconds(3), cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
        }
    }

    private static AgentCommandCompletion ExecuteCommand(AgentDeviceCommand command)
    {
        try
        {
            switch (command.CommandType)
            {
                case "RequestHealth":
                    return new AgentCommandCompletion(true, "health-requested", "A fresh device heartbeat was sent.");

                case "Restart":
                    StartShutdownProcess("/r /t 15 /c \"Restart scheduled by GameDesk Cyber\"");
                    return new AgentCommandCompletion(true, "restart-scheduled", "Windows accepted the restart request.");

                case "Shutdown":
                    StartShutdownProcess("/s /t 15 /c \"Shutdown scheduled by GameDesk Cyber\"");
                    return new AgentCommandCompletion(true, "shutdown-scheduled", "Windows accepted the shutdown request.");

                case "CancelShutdown":
                    StartShutdownProcess("/a");
                    return new AgentCommandCompletion(true, "shutdown-cancelled", "A pending Windows shutdown was cancelled.");

                default:
                    return new AgentCommandCompletion(false, "unsupported-command", "This Agent version does not support the requested command.");
            }
        }
        catch (Exception exception)
        {
            return new AgentCommandCompletion(false, "command-failed", exception.GetType().Name);
        }
    }

    private static void StartShutdownProcess(string arguments)
    {
        var shutdownPath = Path.Combine(Environment.SystemDirectory, "shutdown.exe");
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = shutdownPath,
            Arguments = arguments,
            UseShellExecute = false,
            CreateNoWindow = true
        });

        if (process is null)
            throw new InvalidOperationException("Windows did not start the shutdown utility.");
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