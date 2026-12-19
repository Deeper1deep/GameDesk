using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Services;

public sealed class CyberDevicePresenceWorker(
    IServiceScopeFactory scopeFactory,
    TimeProvider timeProvider,
    ILogger<CyberDevicePresenceWorker> logger) : BackgroundService
{
    private static readonly TimeSpan ScanInterval = TimeSpan.FromSeconds(15);
    private static readonly TimeSpan OfflineAfter = TimeSpan.FromSeconds(45);

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        using var timer = new PeriodicTimer(ScanInterval);
        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                await MarkStaleDevicesOfflineAsync(stoppingToken);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "Cyber device presence scan failed.");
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

    private async Task MarkStaleDevicesOfflineAsync(CancellationToken cancellationToken)
    {
        var cutoff = timeProvider.GetUtcNow() - OfflineAfter;

        await using var scope = scopeFactory.CreateAsyncScope();
        var database = scope.ServiceProvider.GetRequiredService<CyberDbContext>();
        var candidates = await database.Devices
            .Where(x => x.Status == CyberDeviceStatus.Online || x.Status == CyberDeviceStatus.Busy)
            .ToListAsync(cancellationToken);

        // Filter in memory to avoid SQLite DateTimeOffset comparison translation.
        var stale = candidates
            .Where(x => x.LastSeenAtUtc is null || x.LastSeenAtUtc.Value < cutoff)
            .ToList();

        if (stale.Count > 0)
        {
            foreach (var device in stale)
                device.Status = CyberDeviceStatus.Offline;

            await database.SaveChangesAsync(cancellationToken);
            logger.LogInformation("Marked {DeviceCount} stale Cyber devices offline.", stale.Count);
        }

        // Presence is marked Offline after 45 seconds; after five minutes without
        // a heartbeat, freeze any still-running server session at its last heartbeat.
        var pausedSessions = await scope.ServiceProvider
            .GetRequiredService<CyberSessionService>()
            .PauseSessionsForOfflineDevicesAsync(cancellationToken);
        if (pausedSessions > 0)
            logger.LogWarning("Paused {SessionCount} Cyber session(s) after prolonged device heartbeat loss.", pausedSessions);
    }
}