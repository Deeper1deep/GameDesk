using Microsoft.Extensions.DependencyInjection;

namespace GameDesk.Cyber.Server.Services;

public sealed class CyberSessionExpiryWorker(
    IServiceScopeFactory scopeFactory,
    ILogger<CyberSessionExpiryWorker> logger) : BackgroundService
{
    private static readonly TimeSpan ScanInterval = TimeSpan.FromSeconds(1);

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        using var timer = new PeriodicTimer(ScanInterval);
        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                await using var scope = scopeFactory.CreateAsyncScope();
                var sessions = scope.ServiceProvider.GetRequiredService<CyberSessionService>();
                var expiredCount = await sessions.ExpireDueSessionsAsync(stoppingToken);
                if (expiredCount > 0)
                    logger.LogInformation("Automatically expired {SessionCount} prepaid Cyber sessions.", expiredCount);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                logger.LogError(exception, "Cyber session expiry scan failed.");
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