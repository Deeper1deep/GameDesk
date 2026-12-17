using System.Management;
using GameDesk.Cyber.Domain.Sessions;

namespace GameDesk.Cyber.Server.Services;

public sealed class ServerTimeSource : ITimeSource
{
    private readonly TimeProvider _timeProvider;

    public ServerTimeSource(TimeProvider timeProvider, ILogger<ServerTimeSource> logger)
    {
        _timeProvider = timeProvider;
        BootId = ResolveBootId(logger);
    }

    public long WallMilliseconds => _timeProvider.GetUtcNow().ToUnixTimeMilliseconds();
    public long MonotonicMilliseconds => Environment.TickCount64;
    public long BootId { get; }

    private static long ResolveBootId(ILogger logger)
    {
        try
        {
            using var searcher = new ManagementObjectSearcher(
                "SELECT LastBootUpTime FROM Win32_OperatingSystem");
            using var results = searcher.Get();
            foreach (ManagementObject os in results)
            {
                using (os)
                {
                    var raw = os["LastBootUpTime"]?.ToString();
                    if (!string.IsNullOrWhiteSpace(raw))
                        return ManagementDateTimeConverter.ToDateTime(raw).ToUniversalTime().Ticks;
                }
            }
        }
        catch (Exception exception)
        {
            // WMI can be unavailable under Wine, restricted service accounts, or
            // Windows installations without the expected management provider.
            // Session timing remains valid using the monotonic uptime estimate.
            logger.LogWarning(exception, "Could not read Windows boot identity through WMI; using an uptime estimate.");
        }

        var estimatedBootTime = _timeProvider.GetUtcNow()
            .AddMilliseconds(-Environment.TickCount64)
            .ToUnixTimeMilliseconds();
        return Math.DivRem(estimatedBootTime, 60_000L, out _);
    }
}