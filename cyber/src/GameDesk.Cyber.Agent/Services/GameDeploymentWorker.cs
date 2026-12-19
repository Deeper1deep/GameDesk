using System.Diagnostics;
using GameDesk.Cyber.Agent.Models;
using Microsoft.Extensions.Options;

namespace GameDesk.Cyber.Agent.Services;

public sealed class GameDeploymentWorker(
    ILogger<GameDeploymentWorker> logger,
    IOptionsMonitor<AgentOptions> options,
    AgentApiClient api,
    AgentIdentityStore identityStore,
    GameDeploymentInstaller installer) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        try
        {
            api.ConfigureServer(options.CurrentValue.GetServerUri());
        }
        catch (Exception exception)
        {
            logger.LogError(exception, "The Game Depot worker server configuration is invalid.");
            return;
        }

        AgentIdentity? identity = null;
        while (identity is null && !stoppingToken.IsCancellationRequested)
        {
            try
            {
                identity = identityStore.Load();
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "The Game Depot worker could not load the enrolled device identity.");
                return;
            }

            if (identity is null)
            {
                try
                {
                    await Task.Delay(TimeSpan.FromSeconds(5), stoppingToken);
                }
                catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
                {
                    return;
                }
            }
        }

        if (identity is null)
            return;

        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                var deployment = await api.GetNextGameDeploymentAsync(identity, stoppingToken);
                if (deployment is not null)
                {
                    if (IsTargetGameRunning(deployment.ExecutablePath))
                    {
                        await api.DeferGameDeploymentAsync(
                            identity, deployment.DeploymentId,
                            "Waiting for the game process to close.",
                            stoppingToken);
                    }
                    else
                    {
                        try
                        {
                            await InstallWithLeaseRenewalAsync(identity, deployment, stoppingToken);
                            await api.CompleteGameDeploymentAsync(
                                identity, deployment.DeploymentId, true,
                                "The game update was installed and verified.",
                                stoppingToken);
                            logger.LogInformation(
                                "Installed game {GameName} version {Version} on this PC.",
                                deployment.GameName, deployment.Version);
                        }
                        catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
                        {
                            throw;
                        }
                        catch (GameDeploymentDownloadInterruptedException exception)
                        {
                            logger.LogWarning(
                                exception,
                                "Game deployment {DeploymentId} was interrupted; it will resume from the saved partial file.",
                                deployment.DeploymentId);
                            await api.DeferGameDeploymentAsync(
                                identity, deployment.DeploymentId,
                                "Download interrupted; retrying from the last saved byte.",
                                stoppingToken);
                        }
                        catch (Exception exception)
                        {
                            logger.LogError(
                                exception,
                                "Game deployment {DeploymentId} failed.",
                                deployment.DeploymentId);
                            var resultMessage = exception is GameDeploymentRollbackException
                                ? exception.Message
                                : $"Update failed: {exception.GetType().Name}";
                            await api.CompleteGameDeploymentAsync(
                                identity, deployment.DeploymentId, false,
                                resultMessage,
                                stoppingToken);
                        }
                    }
                }
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception, "Game Depot polling or deployment processing failed; it will retry.");
            }

            try
            {
                await Task.Delay(TimeSpan.FromSeconds(5), stoppingToken);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                break;
            }
        }
    }

    private async Task InstallWithLeaseRenewalAsync(
        AgentIdentity identity,
        AgentGameDeployment deployment,
        CancellationToken stoppingToken)
    {
        using var leaseLifetime = CancellationTokenSource.CreateLinkedTokenSource(stoppingToken);
        var renewalTask = MaintainDeploymentLeaseAsync(identity, deployment.DeploymentId, leaseLifetime);
        try
        {
            var installTask = installer.InstallAsync(identity, deployment, api, leaseLifetime.Token);
            var completed = await Task.WhenAny(installTask, renewalTask);
            if (completed == renewalTask)
                await renewalTask;

            await installTask;
        }
        finally
        {
            leaseLifetime.Cancel();
            try
            {
                await renewalTask;
            }
            catch (OperationCanceledException) when (leaseLifetime.IsCancellationRequested)
            {
            }
        }
    }

    private async Task MaintainDeploymentLeaseAsync(
        AgentIdentity identity,
        Guid deploymentId,
        CancellationTokenSource leaseLifetime)
    {
        using var timer = new PeriodicTimer(TimeSpan.FromMinutes(5));
        while (await timer.WaitForNextTickAsync(leaseLifetime.Token))
        {
            var renewed = await api.RenewGameDeploymentLeaseAsync(
                identity, deploymentId, leaseLifetime.Token);
            if (!renewed)
                throw new InvalidOperationException(
                    $"Game Depot lease for deployment {deploymentId} expired or was revoked; installation was stopped.");
            logger.LogDebug("Renewed Game Depot lease for deployment {DeploymentId}.", deploymentId);
        }
    }

    private static bool IsTargetGameRunning(string executablePath)
    {
        var processName = Path.GetFileNameWithoutExtension(executablePath);
        if (string.IsNullOrWhiteSpace(processName))
            return true;

        foreach (var process in Process.GetProcessesByName(processName))
        {
            using (process)
            {
                try
                {
                    if (string.Equals(
                        Path.GetFullPath(process.MainModule?.FileName ?? string.Empty),
                        Path.GetFullPath(executablePath),
                        StringComparison.OrdinalIgnoreCase))
                        return true;
                }
                catch (Exception exception) when (
                    exception is InvalidOperationException or System.ComponentModel.Win32Exception or
                    UnauthorizedAccessException or IOException)
                {
                    // Do not replace files if Windows cannot tell us whether this is
                    // the configured game process.
                    return true;
                }
            }
        }

        return false;
    }
}
