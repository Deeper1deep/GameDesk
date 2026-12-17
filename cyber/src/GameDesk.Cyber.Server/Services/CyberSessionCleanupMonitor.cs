using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Services;

public sealed class CyberSessionCleanupMonitor(
    IServiceScopeFactory scopeFactory,
    TimeProvider timeProvider,
    ILogger<CyberSessionCleanupMonitor> logger) : BackgroundService
{
    private static readonly TimeSpan ScanInterval = TimeSpan.FromMinutes(1);
    private static readonly TimeSpan StallThreshold = TimeSpan.FromMinutes(15);

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        using var timer = new PeriodicTimer(ScanInterval);
        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                await using var scope = scopeFactory.CreateAsyncScope();
                var database = scope.ServiceProvider.GetRequiredService<CyberDbContext>();
                var pendingDevices = await database.Devices
                    .Where(x => x.SessionCleanupPending && x.Status != CyberDeviceStatus.PendingApproval)
                    .ToListAsync(stoppingToken);

                var now = timeProvider.GetUtcNow();
                var changed = false;
                foreach (var device in pendingDevices)
                {
                    if (device.SessionCleanupPendingSinceUtc is null)
                    {
                        device.SessionCleanupPendingSinceUtc = device.RegisteredAtUtc;
                        changed = true;
                    }

                    if (now - device.SessionCleanupPendingSinceUtc.Value < StallThreshold ||
                        device.SessionCleanupStalledAtUtc is not null)
                        continue;

                    device.SessionCleanupStalledAtUtc = now;
                    device.SessionCleanupLastError ??=
                        "The Agent did not confirm profile cleanup within 15 minutes.";
                    logger.LogWarning(
                        "Cyber device {DeviceId} cleanup is stalled. Last error: {CleanupError}",
                        device.Id,
                        device.SessionCleanupLastError);
                    changed = true;
                }

                if (changed)
                    await database.SaveChangesAsync(stoppingToken);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "Cyber session-cleanup stall scan failed.");
            }

            try
            {
                await timer.WaitForNextTickAsync(stoppingToken);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                break;
            }
        }
    }
}
