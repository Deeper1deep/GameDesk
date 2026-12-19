using GameDesk.Cyber.Domain.Sessions;
using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using GameDesk.Cyber.Server.Services;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Xunit;

namespace GameDesk.Cyber.Server.Tests;

public sealed class CyberSessionLifecycleServiceTests
{
    [Fact]
    public async Task StartingSessionRequiresAnOpenShiftAndCapturesThatShift()
    {
        await using var database = await CreateDatabaseAsync();
        var now = DateTimeOffset.UtcNow;
        var owner = CreateOwner();
        var device = CreateDevice("session-requires-shift");
        device.Status = CyberDeviceStatus.Online;
        database.Users.Add(owner);
        database.Devices.Add(device);
        database.PricingSettings.Add(new CyberPricingSettings
        {
            Id = 1, HourlyRateMinor = 6000, MinimumChargeMinor = 100,
            RoundingBucketMilliseconds = 60_000, RoundingMode = "Nearest"
        });
        await database.SaveChangesAsync();

        var service = new CyberSessionService(database,
            new FakeTimeSource(now.ToUnixTimeMilliseconds(), 10_000, 11), TimeProvider.System);
        var noShift = await Assert.ThrowsAsync<SessionServiceException>(() =>
            service.StartAsync(device.Id, "Customer", null, Guid.NewGuid(), owner.Id, CancellationToken.None));
        Assert.Equal(SessionServiceError.ShiftNotOpen, noShift.Error);
        Assert.Empty(await database.Sessions.ToListAsync());

        var shift = new CyberShift
        {
            OpenedByUserId = owner.Id, OpenedAtUtc = now,
            OpeningFloatMinor = 0, OpenShiftKey = 1
        };
        database.Shifts.Add(shift);
        await database.SaveChangesAsync();

        var started = await service.StartAsync(
            device.Id, "Customer", null, Guid.NewGuid(), owner.Id, CancellationToken.None);
        Assert.Equal(shift.Id, (await database.Sessions.SingleAsync()).ShiftId);
        Assert.Equal(device.Id, started.DeviceId);
    }

    [Fact]
    public async Task StartingNamedCustomerSessionPersistsCustomerAndPhoneForHistory()
    {
        await using var database = await CreateDatabaseAsync();
        var now = DateTimeOffset.UtcNow;
        var owner = CreateOwner();
        var device = CreateDevice("customer-history-persistence");
        device.Status = CyberDeviceStatus.Online;
        database.Users.Add(owner);
        database.Devices.Add(device);
        database.PricingSettings.Add(new CyberPricingSettings
        {
            Id = 1, HourlyRateMinor = 6000, MinimumChargeMinor = 100,
            RoundingBucketMilliseconds = 60_000, RoundingMode = "Nearest"
        });
        database.Shifts.Add(new CyberShift
        {
            OpenedByUserId = owner.Id, OpenedAtUtc = now,
            OpeningFloatMinor = 0, OpenShiftKey = 1
        });
        await database.SaveChangesAsync();

        var service = new CyberSessionService(database,
            new FakeTimeSource(now.ToUnixTimeMilliseconds(), 10_000, 11), TimeProvider.System);
        var started = await service.StartAsync(
            device.Id, "  Alex Customer  ", "+1 212 555 0100",
            60 * 60_000, Guid.NewGuid(), owner.Id, CancellationToken.None);

        var customer = await database.Customers.SingleAsync();
        var session = await database.Sessions.SingleAsync();
        Assert.Equal("Alex Customer", customer.Name);
        Assert.Equal("+1 212 555 0100", customer.PhoneNumber);
        Assert.Equal(customer.Id, session.CustomerId);
        Assert.Equal("Alex Customer", started.CustomerName);

        // Customer identity is retained even when the active-session label is cleared
        // as part of disposable customer-profile cleanup.
        session.CustomerName = null;
        await database.SaveChangesAsync();
        var persisted = await database.Customers.AsNoTracking().SingleAsync();
        Assert.Equal(customer.Id, persisted.Id);
        Assert.Equal("+1 212 555 0100", persisted.PhoneNumber);
        Assert.Equal(customer.Id, (await database.Sessions.AsNoTracking().SingleAsync()).CustomerId);
    }

    [Fact]
    public async Task CustomerSessionAndInvoicePaymentHistorySurviveDatabaseRestart()
    {
        var databasePath = Path.Combine(Path.GetTempPath(), $"cyber-customer-history-{Guid.NewGuid():N}.db");
        var options = new DbContextOptionsBuilder<CyberDbContext>()
            .UseSqlite(new SqliteConnectionStringBuilder { DataSource = databasePath, Pooling = false }.ToString())
            .Options;

        try
        {
            var owner = CreateOwner();
            var device = CreateDevice("customer-history-restart");
            var customer = new CyberCustomer
            {
                Name = "Persistent Customer",
                NormalizedName = "PERSISTENT CUSTOMER",
                PhoneNumber = "+1 212 555 0100",
                NormalizedPhoneNumber = "+12125550100"
            };
            var session = CreateSession(device, CyberSessionStatus.Completed, DateTimeOffset.UtcNow, 30 * 60_000);
            session.CustomerId = customer.Id;
            session.Customer = customer;
            session.CustomerName = null;

            var shift = new CyberShift
            {
                OpenedByUserId = owner.Id,
                OpenedAtUtc = DateTimeOffset.UtcNow,
                OpeningFloatMinor = 0
            };
            var payment = new CyberPayment
            {
                SessionId = session.Id,
                ShiftId = shift.Id,
                CashierUserId = owner.Id,
                IdempotencyKey = Guid.NewGuid(),
                InvoiceNumber = "CI-CUSTOMER-0001",
                PaymentMethod = "Cash",
                AmountMinor = 1500,
                ReceivedMinor = 1500,
                ChangeMinor = 0,
                DeviceNameSnapshot = device.DisplayName,
                SessionStartedAtUtc = session.StartedAtUtc,
                SessionEndedAtUtc = session.EndedAtUtc ?? DateTimeOffset.UtcNow,
                ActiveMilliseconds = session.AccumulatedActiveMilliseconds,
                CashierDisplayNameSnapshot = owner.DisplayName,
                PaidAtUtc = DateTimeOffset.UtcNow,
                PaidAtUtcUnixMilliseconds = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
            };

            await using (var firstRun = new CyberDbContext(options))
            {
                await firstRun.Database.EnsureCreatedAsync();
                firstRun.Users.Add(owner);
                firstRun.Devices.Add(device);
                firstRun.Customers.Add(customer);
                firstRun.Sessions.Add(session);
                firstRun.Shifts.Add(shift);
                firstRun.Payments.Add(payment);
                await firstRun.SaveChangesAsync();
            }

            // A new DbContext and SQLite connection model a full server process restart.
            await using (var afterRestart = new CyberDbContext(options))
            {
                var restoredCustomer = await afterRestart.Customers.AsNoTracking().SingleAsync();
                var restoredSession = await afterRestart.Sessions.AsNoTracking().SingleAsync();
                var restoredPayment = await afterRestart.Payments.AsNoTracking().SingleAsync();

                Assert.Equal(customer.Id, restoredCustomer.Id);
                Assert.Equal("Persistent Customer", restoredCustomer.Name);
                Assert.Equal("+1 212 555 0100", restoredCustomer.PhoneNumber);
                Assert.Equal(customer.Id, restoredSession.CustomerId);
                Assert.Null(restoredSession.CustomerName);
                Assert.Equal(session.Id, restoredPayment.SessionId);
                Assert.Equal("CI-CUSTOMER-0001", restoredPayment.InvoiceNumber);
                Assert.Equal(1500, restoredPayment.AmountMinor);

                var customerInvoices = await (
                    from invoicePayment in afterRestart.Payments.AsNoTracking()
                    join customerSession in afterRestart.Sessions.AsNoTracking()
                        on invoicePayment.SessionId equals customerSession.Id
                    where customerSession.CustomerId == restoredCustomer.Id
                    select invoicePayment.InvoiceNumber).ToListAsync();

                Assert.Equal(new[] { "CI-CUSTOMER-0001" }, customerInvoices);
            }
        }
        finally
        {
            if (File.Exists(databasePath))
                File.Delete(databasePath);
        }
    }

    [Fact]
    public async Task SessionCanBeExtendedAfterOriginalLimitHasElapsed()
    {
        await using var database = await CreateDatabaseAsync();
        var now = DateTimeOffset.UtcNow;
        var owner = CreateOwner();
        var device = CreateDevice("session-extend-expired");
        var session = CreateSession(device, CyberSessionStatus.Paused, now, 60 * 60_000);
        session.PlannedDurationMilliseconds = 60 * 60_000;
        database.Users.Add(owner);
        database.Sessions.Add(session);
        await database.SaveChangesAsync();

        var service = new CyberSessionService(database,
            new FakeTimeSource(now.ToUnixTimeMilliseconds(), 50_000, 1), TimeProvider.System);
        var result = await service.ExtendAsync(
            session.Id, 30 * 60_000, Guid.NewGuid(), owner.Id, CancellationToken.None);

        Assert.Equal(60 * 60_000, session.PlannedDurationMilliseconds);
        Assert.Equal(30 * 60_000, session.ExtraPurchasedMilliseconds);
        Assert.Equal(60 * 60_000, result.PlannedDurationMilliseconds);
        Assert.Equal(30 * 60_000, result.ExtraPurchasedMilliseconds);
    }

    [Fact]
    public async Task RunningSessionCanBeExtendedAfterCountdownReachesZeroWithinGraceWindow()
    {
        await using var database = await CreateDatabaseAsync();
        var now = DateTimeOffset.UtcNow;
        var owner = CreateOwner();
        var device = CreateDevice("session-extend-at-zero");
        var session = CreateSession(device, CyberSessionStatus.Running, now, 0);
        session.StartedAtUtc = now;
        session.PlannedDurationMilliseconds = 60 * 60_000;
        session.RunningSinceWallMilliseconds = now.ToUnixTimeMilliseconds();
        session.RunningSinceMonotonicMilliseconds = 0;
        session.RunningSinceBootId = 7;
        database.Users.Add(owner);
        database.Sessions.Add(session);
        await database.SaveChangesAsync();

        // The clock is five seconds past the original limit, but the session
        // remains eligible for extension during the expiry worker's grace window.
        var time = new FakeTimeSource(
            now.AddHours(1).AddSeconds(5).ToUnixTimeMilliseconds(),
            60 * 60_000 + 5_000,
            7);
        var clock = new MutableTimeProvider(now.AddHours(1).AddSeconds(5));
        var service = new CyberSessionService(database, time, clock);

        Assert.Equal(1, await service.ExpireDueSessionsAsync(CancellationToken.None));
        Assert.Equal(CyberSessionStatus.Completed, session.Status);

        // The Agent polls every three seconds, but profile cleanup must remain
        // deferred while this server-reported extension window is still open.
        clock.Advance(TimeSpan.FromSeconds(30));
        var snapshot = await service.GetAgentSessionSnapshotAsync(device.Id, CancellationToken.None);
        Assert.Null(snapshot.Session);
        Assert.True(snapshot.CleanupRequired);
        Assert.InRange(snapshot.ExtensionGraceRemainingMilliseconds!.Value, 29_000, 30_000);

        var result = await service.ExtendAsync(
            session.Id, 30 * 60_000, Guid.NewGuid(), owner.Id, CancellationToken.None);

        Assert.Equal(CyberSessionStatus.Running, session.Status);
        Assert.Equal(30 * 60_000, session.ExtraPurchasedMilliseconds);
        Assert.Equal(30 * 60_000, result.ExtraTimeRemainingMilliseconds);
        Assert.Equal(30 * 60_000, result.RemainingMilliseconds);
        Assert.Null(session.EndedAtUtc);
    }

    [Fact]
    public async Task ExpiryWorkerClosesSessionAfterExtensionGraceWindow()
    {
        await using var database = await CreateDatabaseAsync();
        var now = DateTimeOffset.UtcNow;
        var device = CreateDevice("session-expiry-after-grace");
        var session = CreateSession(device, CyberSessionStatus.Running, now, 0);
        session.StartedAtUtc = now;
        session.PlannedDurationMilliseconds = 60 * 60_000;
        session.RunningSinceWallMilliseconds = now.ToUnixTimeMilliseconds();
        session.RunningSinceMonotonicMilliseconds = 0;
        session.RunningSinceBootId = 8;
        database.Sessions.Add(session);
        await database.SaveChangesAsync();

        var time = new FakeTimeSource(
            now.AddHours(1).AddMinutes(1).ToUnixTimeMilliseconds(),
            60 * 60_000 + 60_000,
            8);
        var service = new CyberSessionService(database, time, TimeProvider.System);

        Assert.Equal(1, await service.ExpireDueSessionsAsync(CancellationToken.None));
        Assert.Equal(CyberSessionStatus.Completed, session.Status);
        Assert.NotNull(session.EndedAtUtc);
        Assert.True(device.SessionCleanupPending);
    }

    [Fact]
    public async Task ExtendingOpenSessionKeepsItsBasePlanOpenEnded()
    {
        await using var database = await CreateDatabaseAsync();
        var now = DateTimeOffset.UtcNow;
        var owner = CreateOwner();
        var session = CreateSession(CreateDevice("session-open-extension"),
            CyberSessionStatus.Paused, now, 10 * 60_000);
        database.Users.Add(owner);
        database.Sessions.Add(session);
        await database.SaveChangesAsync();

        var service = new CyberSessionService(database,
            new FakeTimeSource(now.ToUnixTimeMilliseconds(), 70_000, 2), TimeProvider.System);
        var result = await service.ExtendAsync(
            session.Id, 30 * 60_000, Guid.NewGuid(), owner.Id, CancellationToken.None);

        Assert.Null(session.PlannedDurationMilliseconds);
        Assert.Equal(10 * 60_000, session.ExtensionBaseActiveMilliseconds);
        Assert.Equal(30 * 60_000, session.ExtraPurchasedMilliseconds);
        Assert.Equal(30 * 60_000, result.ExtraTimeRemainingMilliseconds);
    }

    [Fact]
    public async Task PausedSessionIsAutoClosedAfterThirtyMinutesWithoutChargingPausedTime()
    {
        await using var database = await CreateDatabaseAsync();
        var now = DateTimeOffset.UtcNow;
        var device = CreateDevice("session-paused-cleanup");
        var session = CreateSession(device, CyberSessionStatus.Paused, now, 20 * 60_000);
        session.CustomerName = "Temporary Customer";
        database.Sessions.Add(session);
        await database.SaveChangesAsync();
        database.SessionEvents.Add(new CyberSessionEvent
        {
            SessionId = session.Id,
            EventType = "Paused",
            IdempotencyKey = $"{session.Id:N}:paused:test",
            OccurredAtUtc = now.AddMinutes(-31),
            AccumulatedActiveMilliseconds = 20 * 60_000
        });
        await database.SaveChangesAsync();

        var service = new CyberSessionService(database,
            new FakeTimeSource(now.ToUnixTimeMilliseconds(), 100_000, 3), TimeProvider.System);
        var count = await service.ExpireDueSessionsAsync(CancellationToken.None);

        Assert.Equal(1, count);
        Assert.Equal(CyberSessionStatus.Completed, session.Status);
        Assert.Equal(20 * 60_000, session.AccumulatedActiveMilliseconds);
        Assert.Null(session.CustomerName);
        Assert.NotNull(session.EndedAtUtc);
        Assert.True(device.SessionCleanupPending);
        Assert.Equal(CyberDeviceStatus.Online, device.Status);
        Assert.True(await database.SessionEvents.AnyAsync(x =>
            x.SessionId == session.Id && x.EventType == "AutoClosedAfterPause"));
    }

    [Fact]
    public async Task SessionCanExpireExtendExpireAgainWithoutBreakingTheExpiryBatch()
    {
        await using var database = await CreateDatabaseAsync();
        var now = DateTimeOffset.UtcNow;
        const long hour = 60 * 60_000;
        const long halfHour = 30 * 60_000;
        const long bootId = 42;

        var renewedDevice = CreateDevice("session-expire-extend-expire");
        var renewedSession = CreateSession(renewedDevice, CyberSessionStatus.Running, now, 0);
        renewedSession.PlannedDurationMilliseconds = hour;
        renewedSession.RunningSinceWallMilliseconds = now.ToUnixTimeMilliseconds();
        renewedSession.RunningSinceMonotonicMilliseconds = 0;
        renewedSession.RunningSinceBootId = bootId;

        database.Sessions.Add(renewedSession);
        await database.SaveChangesAsync();

        var firstExpiryTime = new FakeTimeSource(
            now.AddMilliseconds(hour).ToUnixTimeMilliseconds(), hour, bootId);
        var firstExpiryService = new CyberSessionService(database, firstExpiryTime, TimeProvider.System);

        Assert.Equal(1, await firstExpiryService.ExpireDueSessionsAsync(CancellationToken.None));
        Assert.Equal(CyberSessionStatus.Completed, renewedSession.Status);
        Assert.Equal(1, await database.SessionEvents.CountAsync(x =>
            x.SessionId == renewedSession.Id && x.EventType == "Expired"));

        await firstExpiryService.ExtendAsync(
            renewedSession.Id, halfHour, Guid.NewGuid(), Guid.NewGuid(), CancellationToken.None);

        Assert.Equal(CyberSessionStatus.Running, renewedSession.Status);
        Assert.False(renewedDevice.SessionCleanupPending);
        Assert.Equal(CyberDeviceStatus.Busy, renewedDevice.Status);

        // A second device becomes due in the same scan as the renewed session.
        var batchDevice = CreateDevice("session-expiry-batch-peer");
        var batchSession = CreateSession(
            batchDevice, CyberSessionStatus.Running, now.AddMinutes(30), 0);
        batchSession.PlannedDurationMilliseconds = hour;
        batchSession.RunningSinceWallMilliseconds = now.AddMinutes(30).ToUnixTimeMilliseconds();
        batchSession.RunningSinceMonotonicMilliseconds = halfHour;
        batchSession.RunningSinceBootId = bootId;
        database.Sessions.Add(batchSession);
        await database.SaveChangesAsync();

        var secondExpiryTime = new FakeTimeSource(
            now.AddMilliseconds(hour + halfHour).ToUnixTimeMilliseconds(),
            hour + halfHour,
            bootId);
        var secondExpiryService = new CyberSessionService(database, secondExpiryTime, TimeProvider.System);

        Assert.Equal(2, await secondExpiryService.ExpireDueSessionsAsync(CancellationToken.None));

        Assert.Equal(CyberSessionStatus.Completed, renewedSession.Status);
        Assert.Equal(CyberSessionStatus.Completed, batchSession.Status);
        Assert.Equal(CyberDeviceStatus.Online, renewedDevice.Status);
        Assert.Equal(CyberDeviceStatus.Online, batchDevice.Status);
        Assert.True(renewedDevice.SessionCleanupPending);
        Assert.True(batchDevice.SessionCleanupPending);
        Assert.Equal(2, await database.SessionEvents.CountAsync(x =>
            x.SessionId == renewedSession.Id && x.EventType == "Expired"));
        Assert.Single(await database.SessionEvents.Where(x =>
            x.SessionId == batchSession.Id && x.EventType == "Expired").ToListAsync());
    }

    [Fact]
    public async Task OfflineDevicePausesRunningSessionAtLastHeartbeatWithoutChargingOutage()
    {
        await using var database = await CreateDatabaseAsync();
        var now = DateTimeOffset.UtcNow;
        const long bootId = 77;
        const long outageMilliseconds = 6 * 60_000;
        const long runningMilliseconds = 30 * 60_000;
        var device = CreateDevice("session-agent-offline-pause");
        device.Status = CyberDeviceStatus.Offline;
        device.LastSeenAtUtc = now.AddMilliseconds(-outageMilliseconds);
        var session = CreateSession(device, CyberSessionStatus.Running, now, 0);
        session.StartedAtUtc = now.AddMilliseconds(-runningMilliseconds);
        session.RunningSinceWallMilliseconds = session.StartedAtUtc.ToUnixTimeMilliseconds();
        session.RunningSinceMonotonicMilliseconds = 0;
        session.RunningSinceBootId = bootId;
        database.Sessions.Add(session);
        await database.SaveChangesAsync();

        var time = new FakeTimeSource(now.ToUnixTimeMilliseconds(), runningMilliseconds, bootId);
        var clock = new MutableTimeProvider(now);
        var service = new CyberSessionService(database, time, clock);

        Assert.Equal(1, await service.PauseSessionsForOfflineDevicesAsync(CancellationToken.None));

        Assert.Equal(CyberSessionStatus.Paused, session.Status);
        Assert.Equal(runningMilliseconds - outageMilliseconds, session.AccumulatedActiveMilliseconds);
        Assert.Null(session.RunningSinceMonotonicMilliseconds);
        Assert.Contains(await database.SessionEvents.ToListAsync(),
            x => x.SessionId == session.Id && x.EventType == "AgentOfflinePaused");

        clock.Advance(TimeSpan.FromMinutes(10));
        var snapshot = await service.GetAgentSessionSnapshotAsync(device.Id, CancellationToken.None);
        Assert.Equal("Paused", snapshot.Session!.Status);
        Assert.Equal(runningMilliseconds - outageMilliseconds, snapshot.Session.ActiveMilliseconds);
    }

    private static async Task<CyberDbContext> CreateDatabaseAsync()
    {
        var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>()
            .UseSqlite(connection)
            .Options;
        var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();
        return database;
    }

    private static CyberUser CreateOwner() => new()
    {
        UserName = "owner",
        NormalizedUserName = "OWNER",
        DisplayName = "Shop Owner",
        PasswordVerifier = "test-verifier",
        Role = CyberUserRole.Owner
    };

    private static CyberDevice CreateDevice(string code) => new()
    {
        DeviceCode = code,
        DisplayName = code,
        MachineName = code,
        OperatingSystem = "Windows",
        AgentVersion = "1.0.0",
        LauncherVersion = "1.0.0",
        Status = CyberDeviceStatus.Busy,
        SessionCleanupPending = false
    };

    private static CyberSession CreateSession(
        CyberDevice device,
        CyberSessionStatus status,
        DateTimeOffset now,
        long activeMilliseconds) => new()
    {
        Device = device,
        Status = status,
        StartedAtUtc = now.AddMilliseconds(-activeMilliseconds),
        AccumulatedActiveMilliseconds = activeMilliseconds,
        HourlyRateMinor = 6000,
        MinimumChargeMinor = 100,
        RoundingBucketMilliseconds = 60_000,
        RoundingMode = "Nearest"
    };

    private sealed class MutableTimeProvider(DateTimeOffset initialUtc) : TimeProvider
    {
        private DateTimeOffset utcNow = initialUtc;
        public override DateTimeOffset GetUtcNow() => utcNow;
        public void Advance(TimeSpan amount) => utcNow = utcNow.Add(amount);
    }

    private sealed class FakeTimeSource(
        long wallMilliseconds,
        long monotonicMilliseconds,
        long bootId) : ITimeSource
    {
        public long WallMilliseconds { get; } = wallMilliseconds;
        public long MonotonicMilliseconds { get; } = monotonicMilliseconds;
        public long BootId { get; } = bootId;
    }
}
