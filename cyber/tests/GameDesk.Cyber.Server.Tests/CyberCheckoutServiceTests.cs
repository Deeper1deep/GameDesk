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
        session.ShiftId = shift.ShiftId;
        await database.SaveChangesAsync();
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
    public async Task GetCurrentShiftTranslatesAndReturnsOpenShiftOnSqlite()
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
        database.Users.Add(cashier);
        await database.SaveChangesAsync();

        var service = new CyberCheckoutService(database, TimeProvider.System);
        var opened = await service.OpenShiftAsync(1250, cashier.Id, CancellationToken.None);
        var current = await service.GetCurrentShiftAsync(CancellationToken.None);

        Assert.True(current.IsOpen);
        Assert.Equal(opened.ShiftId, current.ShiftId);
        Assert.Equal(1250, current.OpeningFloatMinor);

        await service.CloseShiftAsync(1250, cashier.Id, CancellationToken.None);
        var closed = await service.GetCurrentShiftAsync(CancellationToken.None);
        Assert.False(closed.IsOpen);
        Assert.Null(closed.ShiftId);
    }

    [Fact]
    public async Task CheckoutCannotUseANewShiftDifferentFromTheSessionShift()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var cashier = new CyberUser
        {
            UserName = "owner", NormalizedUserName = "OWNER", DisplayName = "Shop Owner",
            PasswordVerifier = "test-verifier", Role = CyberUserRole.Owner
        };
        var device = new CyberDevice
        {
            DeviceCode = "device-shift-mismatch", DisplayName = "PC Shift Mismatch",
            MachineName = "PC-SHIFT-MISMATCH", OperatingSystem = "Windows",
            AgentVersion = "1.0.0", LauncherVersion = "1.0.0",
            Status = CyberDeviceStatus.Online, SessionCleanupPending = false
        };
        var oldShift = new CyberShift
        {
            OpenedByUserId = cashier.Id, OpenedAtUtc = DateTimeOffset.UtcNow.AddHours(-2),
            OpeningFloatMinor = 0, OpenShiftKey = null,
            ClosedByUserId = cashier.Id, ClosedAtUtc = DateTimeOffset.UtcNow.AddHours(-1)
        };
        var session = new CyberSession
        {
            Device = device, ShiftId = oldShift.Id, Status = CyberSessionStatus.Completed,
            StartedAtUtc = DateTimeOffset.UtcNow.AddMinutes(-15), EndedAtUtc = DateTimeOffset.UtcNow,
            AccumulatedActiveMilliseconds = 900_000, HourlyRateMinor = 6000,
            MinimumChargeMinor = 100, RoundingBucketMilliseconds = 60_000,
            RoundingMode = "Nearest", FinalPlayChargeMinor = 500
        };
        database.Users.Add(cashier);
        database.Shifts.Add(oldShift);
        database.Sessions.Add(session);
        await database.SaveChangesAsync();

        var service = new CyberCheckoutService(database, TimeProvider.System);
        await service.OpenShiftAsync(0, cashier.Id, CancellationToken.None);
        var mismatch = await Assert.ThrowsAsync<CheckoutServiceException>(() =>
            service.CheckoutAsync(session.Id, "Cash", 500, Guid.NewGuid(), cashier.Id, CancellationToken.None));
        Assert.Equal(CheckoutServiceError.ShiftNotOpen, mismatch.Error);
        Assert.Empty(await database.Payments.ToListAsync());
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

        var openedShift = await service.OpenShiftAsync(0, cashier.Id, CancellationToken.None);
        session.ShiftId = openedShift.ShiftId;
        await database.SaveChangesAsync();
        var badTender = await Assert.ThrowsAsync<CheckoutServiceException>(() =>
            service.CheckoutAsync(
                session.Id, "Card", 501, Guid.NewGuid(), cashier.Id, CancellationToken.None));
        Assert.Equal(CheckoutServiceError.InvalidRequest, badTender.Error);
    }

    [Fact]
    public async Task FullInvoiceRefundRequiresReasonAndWritesActorAudit()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();
        var (cashier, invoice) = await CreatePaidInvoiceAsync(database);
        var service = new CyberCheckoutService(database, TimeProvider.System);

        var missingReason = await Assert.ThrowsAsync<CheckoutServiceException>(() =>
            service.RefundInvoiceAsync(invoice.InvoiceNumber, "  ", cashier.Id, CancellationToken.None));
        Assert.Equal(CheckoutServiceError.InvalidRequest, missingReason.Error);

        var refunded = await service.RefundInvoiceAsync(
            invoice.InvoiceNumber, "Customer requested a full refund", cashier.Id, CancellationToken.None);

        Assert.Equal("Refunded", refunded.Status);
        Assert.Equal(invoice.AmountMinor, refunded.AmountMinor);
        Assert.Equal("Customer requested a full refund", refunded.RefundReason);
        Assert.NotNull(refunded.RefundedAtUtc);
        var audit = await database.AuditEntries.SingleAsync(x => x.Action == "invoice.refunded");
        Assert.Equal(cashier.Id, audit.ActorUserId);
        Assert.Equal("invoice", audit.TargetType);
        Assert.Equal(invoice.InvoiceNumber, audit.TargetId);
        Assert.Contains("Customer requested a full refund", audit.DetailsJson);
        var shift = await service.GetCurrentShiftAsync(CancellationToken.None);
        Assert.Equal(invoice.AmountMinor, shift.CashRefundsMinor);
        Assert.Equal(0, shift.ExpectedCashMinor);

        var duplicate = await Assert.ThrowsAsync<CheckoutServiceException>(() =>
            service.RefundInvoiceAsync(invoice.InvoiceNumber, "Second refund attempt", cashier.Id, CancellationToken.None));
        Assert.Equal(CheckoutServiceError.InvalidRequest, duplicate.Error);
    }

    [Fact]
    public async Task PaidInvoiceCanBeCancelledWithReasonAndAudit()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();
        var (cashier, invoice) = await CreatePaidInvoiceAsync(database);
        var service = new CyberCheckoutService(database, TimeProvider.System);

        var cancelled = await service.CancelInvoiceAsync(
            invoice.InvoiceNumber, "Duplicate invoice created in error", cashier.Id, CancellationToken.None);

        Assert.Equal("Cancelled", cancelled.Status);
        Assert.Equal("Duplicate invoice created in error", cancelled.CancellationReason);
        Assert.NotNull(cancelled.CancelledAtUtc);
        var audit = await database.AuditEntries.SingleAsync(x => x.Action == "invoice.cancelled");
        Assert.Equal(cashier.Id, audit.ActorUserId);
        Assert.Equal(invoice.InvoiceNumber, audit.TargetId);

        var report = await service.GetDailyReportAsync(DateOnly.FromDateTime(DateTime.Now), CancellationToken.None);
        Assert.Equal(0, report.TotalSalesMinor);
        Assert.Equal(invoice.AmountMinor, report.TotalCancelledMinor);
        Assert.Equal(0, report.PaidSessionsCount);
    }

    [Fact]
    public async Task DailyRevenueSubtractsFullRefundInsteadOfCountingItAsNewIncome()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();
        var (cashier, invoice) = await CreatePaidInvoiceAsync(database);
        var service = new CyberCheckoutService(database, TimeProvider.System);

        await service.RefundInvoiceAsync(
            invoice.InvoiceNumber, "Service issue - full refund", cashier.Id, CancellationToken.None);

        var report = await service.GetDailyReportAsync(DateOnly.FromDateTime(DateTime.Now), CancellationToken.None);
        Assert.Equal(invoice.AmountMinor, report.TotalSalesMinor);
        Assert.Equal(invoice.AmountMinor, report.TotalRefundsMinor);
        Assert.Equal(0, report.NetRevenueMinor);
        Assert.Equal(1, report.PaidSessionsCount);
    }

    private static async Task<(CyberUser Cashier, CyberInvoiceView Invoice)> CreatePaidInvoiceAsync(
        CyberDbContext database)
    {
        var cashier = new CyberUser
        {
            UserName = "invoice-owner",
            NormalizedUserName = "INVOICE-OWNER",
            DisplayName = "Invoice Manager",
            PasswordVerifier = "test-verifier",
            Role = CyberUserRole.Owner
        };
        var device = new CyberDevice
        {
            DeviceCode = $"invoice-{Guid.NewGuid():N}",
            DisplayName = "Invoice Test PC",
            MachineName = "INVOICE-PC",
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
        var shift = await service.OpenShiftAsync(0, cashier.Id, CancellationToken.None);
        session.ShiftId = shift.ShiftId;
        await database.SaveChangesAsync();
        var invoice = await service.CheckoutAsync(
            session.Id, "Cash", 850, Guid.NewGuid(), cashier.Id, CancellationToken.None);
        return (cashier, invoice);
    }

    [Fact]
    public async Task PeriodReportTotalsRefundsAndBreaksRevenueDownByDevice()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var day = new DateOnly(2026, 12, 19);
        var start = new DateTimeOffset(2026, 12, 19, 8, 0, 0, TimeSpan.Zero);
        var paidAt = new DateTimeOffset(2026, 12, 19, 10, 0, 0, TimeSpan.Zero);
        var cashier = new CyberUser
        {
            UserName = "report-owner", NormalizedUserName = "REPORT-OWNER",
            DisplayName = "Report Owner", PasswordVerifier = "test-verifier",
            Role = CyberUserRole.Owner
        };
        var firstDevice = new CyberDevice
        {
            DeviceCode = "report-01", DisplayName = "PC Report 01", MachineName = "REPORT-01",
            OperatingSystem = "Windows", AgentVersion = "1.0.0", LauncherVersion = "1.0.0"
        };
        var secondDevice = new CyberDevice
        {
            DeviceCode = "report-02", DisplayName = "PC Report 02", MachineName = "REPORT-02",
            OperatingSystem = "Windows", AgentVersion = "1.0.0", LauncherVersion = "1.0.0"
        };
        var firstSession = new CyberSession
        {
            Device = firstDevice, Status = CyberSessionStatus.Completed,
            StartedAtUtc = start, EndedAtUtc = start.AddHours(1),
            AccumulatedActiveMilliseconds = 3_600_000, FinalPlayChargeMinor = 1_000,
            RoundingBucketMilliseconds = 60_000
        };
        var secondSession = new CyberSession
        {
            Device = secondDevice, Status = CyberSessionStatus.Completed,
            StartedAtUtc = start.AddHours(2), EndedAtUtc = start.AddHours(2.5),
            AccumulatedActiveMilliseconds = 1_800_000, FinalPlayChargeMinor = 500,
            RoundingBucketMilliseconds = 60_000
        };
        var shift = new CyberShift
        {
            OpenedByUserId = cashier.Id, OpenedAtUtc = start,
            OpeningFloatMinor = 0, OpenShiftKey = null
        };
        var firstPayment = new CyberPayment
        {
            SessionId = firstSession.Id, ShiftId = shift.Id, CashierUserId = cashier.Id,
            IdempotencyKey = Guid.NewGuid(), InvoiceNumber = "REPORT-INV-001",
            PaymentMethod = "Cash", AmountMinor = 1_000, ReceivedMinor = 1_000,
            DeviceNameSnapshot = firstDevice.DisplayName, SessionStartedAtUtc = start,
            SessionEndedAtUtc = start.AddHours(1), ActiveMilliseconds = 3_600_000,
            CashierDisplayNameSnapshot = cashier.DisplayName, PaidAtUtc = paidAt,
            PaidAtUtcUnixMilliseconds = paidAt.ToUnixTimeMilliseconds()
        };
        var secondPayment = new CyberPayment
        {
            SessionId = secondSession.Id, ShiftId = shift.Id, CashierUserId = cashier.Id,
            IdempotencyKey = Guid.NewGuid(), InvoiceNumber = "REPORT-INV-002",
            PaymentMethod = "Card", AmountMinor = 500, ReceivedMinor = 500,
            DeviceNameSnapshot = secondDevice.DisplayName, SessionStartedAtUtc = secondSession.StartedAtUtc,
            SessionEndedAtUtc = secondSession.EndedAtUtc!.Value, ActiveMilliseconds = 1_800_000,
            CashierDisplayNameSnapshot = cashier.DisplayName, PaidAtUtc = paidAt.AddMinutes(5),
            PaidAtUtcUnixMilliseconds = paidAt.AddMinutes(5).ToUnixTimeMilliseconds(),
            RefundedAtUtc = paidAt.AddMinutes(30),
            RefundedAtUtcUnixMilliseconds = paidAt.AddMinutes(30).ToUnixTimeMilliseconds(),
            RefundReason = "Report test refund", RefundedByUserId = cashier.Id
        };

        database.Users.Add(cashier);
        database.Shifts.Add(shift);
        database.Sessions.AddRange(firstSession, secondSession);
        database.Payments.AddRange(firstPayment, secondPayment);
        await database.SaveChangesAsync();

        var service = new CyberReportingService(database);
        var report = await service.GetPeriodReportAsync(day, day, CancellationToken.None);

        Assert.Equal(1_500, report.TotalRevenueMinor);
        Assert.Equal(500, report.TotalRefundsMinor);
        Assert.Equal(1_000, report.NetRevenueMinor);
        Assert.Equal(2, report.SessionsCount);
        Assert.Equal(2, report.Devices.Count);
        var first = Assert.Single(report.Devices, x => x.DeviceId == firstDevice.Id);
        var second = Assert.Single(report.Devices, x => x.DeviceId == secondDevice.Id);
        Assert.Equal(1_000, first.RevenueMinor);
        Assert.Equal(1, first.SessionsCount);
        Assert.Equal(1d, first.ActiveHours, 3);
        Assert.Equal(0, second.RevenueMinor);
        Assert.Equal(1, second.SessionsCount);
        Assert.Equal(0.5d, second.ActiveHours, 3);
    }

}
