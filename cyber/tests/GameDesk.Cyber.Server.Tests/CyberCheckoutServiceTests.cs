using Xunit;
using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using GameDesk.Cyber.Server.Services;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Tests;

public sealed class CyberCheckoutServiceTests
{
    [Fact]
    public async Task CashCheckoutCreatesOneInvoiceAndShiftCloseReconcilesCash()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>()
            .UseSqlite(connection)
            .Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var cashier = new CyberUser
        {
            UserName = "owner",
            NormalizedUserName = "OWNER",
            DisplayName = "Shop Owner",
            PasswordVerifier = "test-verifier",
            Role = CyberUserRole.Owner
        };
        var device = new CyberDevice
        {
            DeviceCode = "device-01",
            DisplayName = "PC 01",
            MachineName = "PC-01",
            OperatingSystem = "Windows",
            AgentVersion = "1.0.0",
            LauncherVersion = "1.0.0",
            Status = CyberDeviceStatus.Online,
            SessionCleanupPending = false
        };
        var session = new CyberSession
        {
            Device = device,
            Status = CyberSessionStatus.Completed,
            StartedAtUtc = DateTimeOffset.UtcNow.AddMinutes(-30),
            EndedAtUtc = DateTimeOffset.UtcNow,
            AccumulatedActiveMilliseconds = 1_800_000,
            HourlyRateMinor = 6000,
            MinimumChargeMinor = 100,
            RoundingBucketMilliseconds = 60_000,
            RoundingMode = "Nearest",
            FinalPlayChargeMinor = 850
        };
        database.Users.Add(cashier);
        database.Devices.Add(device);
        database.Sessions.Add(session);
        await database.SaveChangesAsync();

        var service = new CyberCheckoutService(database, TimeProvider.System);
        var shift = await service.OpenShiftAsync(10_000, cashier.Id, CancellationToken.None);
        Assert.True(shift.IsOpen);
        Assert.Equal(10_000, shift.OpeningFloatMinor);
        var duplicateOpen = await Assert.ThrowsAsync<CheckoutServiceException>(() =>
            service.OpenShiftAsync(0, cashier.Id, CancellationToken.None));
        Assert.Equal(CheckoutServiceError.ShiftAlreadyOpen, duplicateOpen.Error);

        var key = Guid.NewGuid();
        var invoice = await service.CheckoutAsync(
            session.Id, "cash", 1_000, key, cashier.Id, CancellationToken.None);

        Assert.StartsWith("GDC-", invoice.InvoiceNumber);
        Assert.Equal(850, invoice.AmountMinor);
        Assert.Equal(1_000, invoice.ReceivedMinor);
        Assert.Equal(150, invoice.ChangeMinor);
        Assert.Equal("Shop Owner", invoice.CashierDisplayName);

        var replay = await service.CheckoutAsync(
            session.Id, "Cash", 1_000, key, cashier.Id, CancellationToken.None);
        Assert.Equal(invoice.InvoiceNumber, replay.InvoiceNumber);

        await Assert.ThrowsAsync<CheckoutServiceException>(() =>
            service.CheckoutAsync(
                session.Id, "Cash", 1_000, Guid.NewGuid(), cashier.Id, CancellationToken.None));

        await service.AddExpenseAsync(
            "Cleaning supplies", "Cash", 200, cashier.Id, CancellationToken.None);
        var closed = await service.CloseShiftAsync(10_600, cashier.Id, CancellationToken.None);

        Assert.False(closed.IsOpen);
        Assert.Equal(10_650, closed.ExpectedCashMinor);
        Assert.Equal(-50, closed.CashDifferenceMinor);

        var savedInvoice = await service.GetInvoiceAsync(invoice.InvoiceNumber, CancellationToken.None);
        Assert.NotNull(savedInvoice);
        Assert.Equal(session.Id, savedInvoice.SessionId);

        var report = await service.GetDailyReportAsync(
            DateOnly.FromDateTime(DateTime.Now), CancellationToken.None);
        Assert.Equal(850, report.TotalSalesMinor);
        Assert.Equal(850, report.CashSalesMinor);
        Assert.Equal(200, report.TotalExpensesMinor);
        Assert.Equal(200, report.CashExpensesMinor);
        Assert.Equal(650, report.NetRevenueMinor);
        Assert.Equal(1, report.PaidSessionsCount);
    }

    [Fact]
    public async Task CheckoutRequiresAnOpenShiftAndNonCashTenderMustMatchInvoice()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>()
            .UseSqlite(connection)
            .Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var cashier = new CyberUser
        {
            UserName = "owner",
            NormalizedUserName = "OWNER",
            DisplayName = "Shop Owner",
            PasswordVerifier = "test-verifier",
            Role = CyberUserRole.Owner
        };
        var device = new CyberDevice
        {
            DeviceCode = "device-02",
            DisplayName = "PC 02",
            MachineName = "PC-02",
            OperatingSystem = "Windows",
            AgentVersion = "1.0.0",
            LauncherVersion = "1.0.0",
            Status = CyberDeviceStatus.Online,
            SessionCleanupPending = false
        };
        var session = new CyberSession
        {
            Device = device,
            Status = CyberSessionStatus.Completed,
            StartedAtUtc = DateTimeOffset.UtcNow.AddMinutes(-15),
            EndedAtUtc = DateTimeOffset.UtcNow,
            AccumulatedActiveMilliseconds = 900_000,
            HourlyRateMinor = 6000,
            MinimumChargeMinor = 100,
            RoundingBucketMilliseconds = 60_000,
            RoundingMode = "Nearest",
            FinalPlayChargeMinor = 500
        };
        database.Users.Add(cashier);
        database.Devices.Add(device);
        database.Sessions.Add(session);
        await database.SaveChangesAsync();

        var service = new CyberCheckoutService(database, TimeProvider.System);
        var noShift = await Assert.ThrowsAsync<CheckoutServiceException>(() =>
            service.CheckoutAsync(
                session.Id, "Cash", 500, Guid.NewGuid(), cashier.Id, CancellationToken.None));
        Assert.Equal(CheckoutServiceError.ShiftNotOpen, noShift.Error);

        await service.OpenShiftAsync(0, cashier.Id, CancellationToken.None);
        var badTender = await Assert.ThrowsAsync<CheckoutServiceException>(() =>
            service.CheckoutAsync(
                session.Id, "Card", 501, Guid.NewGuid(), cashier.Id, CancellationToken.None));
        Assert.Equal(CheckoutServiceError.InvalidRequest, badTender.Error);
    }
}
