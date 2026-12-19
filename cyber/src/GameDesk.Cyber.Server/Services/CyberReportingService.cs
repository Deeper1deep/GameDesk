using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Services;

public sealed record CyberDevicePeriodReportView(
    Guid DeviceId, string DeviceName, long RevenueMinor, int SessionsCount, double ActiveHours);

public sealed record CyberPeriodReportView(
    DateOnly FromDate, DateOnly ToDate, long TotalRevenueMinor, long TotalRefundsMinor,
    long NetRevenueMinor, int SessionsCount, IReadOnlyList<CyberDevicePeriodReportView> Devices);

public sealed class CyberReportingService(CyberDbContext database)
{
    public async Task<CyberPeriodReportView> GetPeriodReportAsync(
        DateOnly fromDate, DateOnly toDate, CancellationToken cancellationToken)
    {
        if (toDate < fromDate || toDate.DayNumber - fromDate.DayNumber > 3660)
            throw new ArgumentOutOfRangeException(nameof(toDate), "Choose a valid date range of no more than ten years.");

        var localStart = DateTime.SpecifyKind(fromDate.ToDateTime(TimeOnly.MinValue), DateTimeKind.Unspecified);
        var localEnd = DateTime.SpecifyKind(toDate.AddDays(1).ToDateTime(TimeOnly.MinValue), DateTimeKind.Unspecified);
        var fromUtc = new DateTimeOffset(TimeZoneInfo.ConvertTimeToUtc(localStart, TimeZoneInfo.Local));
        var toUtc = new DateTimeOffset(TimeZoneInfo.ConvertTimeToUtc(localEnd, TimeZoneInfo.Local));
        var fromMs = fromUtc.ToUnixTimeMilliseconds();
        var toMs = toUtc.ToUnixTimeMilliseconds();

        var sessions = await database.Sessions.AsNoTracking().ToListAsync(cancellationToken);
        var devices = await database.Devices.AsNoTracking().ToListAsync(cancellationToken);
        var payments = await database.Payments.AsNoTracking().ToListAsync(cancellationToken);

        var periodSessions = sessions
            .Where(x => x.StartedAtUtc >= fromUtc && x.StartedAtUtc < toUtc)
            .ToArray();
        var sessionDevices = sessions.ToDictionary(x => x.Id, x => x.DeviceId);
        var periodPayments = payments
            .Where(x => x.PaidAtUtcUnixMilliseconds >= fromMs &&
                        x.PaidAtUtcUnixMilliseconds < toMs &&
                        (x.CancelledAtUtcUnixMilliseconds == 0 || x.CancelledAtUtcUnixMilliseconds >= toMs))
            .ToArray();
        var periodRefunds = payments
            .Where(x => x.RefundedAtUtcUnixMilliseconds >= fromMs &&
                        x.RefundedAtUtcUnixMilliseconds < toMs)
            .ToArray();

        var totalRevenue = periodPayments.Sum(x => x.AmountMinor);
        var totalRefunds = periodRefunds.Sum(x => x.AmountMinor);
        var deviceRows = devices
            .OrderBy(x => x.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .Select(device =>
            {
                var deviceSessions = periodSessions.Where(x => x.DeviceId == device.Id).ToArray();
                var deviceSessionIds = deviceSessions.Select(x => x.Id).ToHashSet();
                var revenue = periodPayments.Where(x =>
                    sessionDevices.TryGetValue(x.SessionId, out var deviceId) && deviceId == device.Id)
                    .Sum(x => x.AmountMinor);
                var refunds = periodRefunds.Where(x =>
                    sessionDevices.TryGetValue(x.SessionId, out var deviceId) && deviceId == device.Id)
                    .Sum(x => x.AmountMinor);
                var activeMilliseconds = deviceSessions.Sum(x => x.AccumulatedActiveMilliseconds);
                return new CyberDevicePeriodReportView(
                    device.Id, device.DisplayName, revenue - refunds, deviceSessions.Length,
                    activeMilliseconds / 3_600_000d);
            })
            .ToArray();

        return new CyberPeriodReportView(
            fromDate, toDate, totalRevenue, totalRefunds, totalRevenue - totalRefunds,
            periodSessions.Length, deviceRows);
    }
}
