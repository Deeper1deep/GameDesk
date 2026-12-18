using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Domain.Sessions;
using GameDesk.Cyber.Server.Persistence;
using GameDesk.Cyber.Server.Services;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Xunit;

namespace GameDesk.Cyber.Server.Tests;

public sealed class CyberGameServiceCustomerDataReviewTests
{
    [Fact]
    public async Task UnreviewedInstallationCannotBePromotedWithoutSpecificReviewNotes()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var (device, game) = await SeedGameAndDeviceAsync(database);
        var service = new CyberGameService(database, null!, TimeProvider.System);

        var unreviewed = await service.SaveInstallationAsync(
            device.Id,
            game.Id,
            CreateRequest(customerDataIsolationVerified: false, reviewNotes: null),
            CancellationToken.None);

        Assert.NotNull(unreviewed);
        Assert.False(unreviewed.CustomerDataIsolationVerified);
        Assert.Empty(unreviewed.CustomerDataReviewNotes);
        Assert.Null(unreviewed.CustomerDataReviewedAtUtc);

        var rejected = await Assert.ThrowsAsync<ArgumentException>(() =>
            service.SaveInstallationAsync(
                device.Id,
                game.Id,
                CreateRequest(customerDataIsolationVerified: true, reviewNotes: "Only checked AppData."),
                CancellationToken.None));

        Assert.Contains("30 to 500 characters", rejected.Message);

        var persisted = await database.GameInstallations.SingleAsync();
        Assert.False(persisted.CustomerDataIsolationVerified);
        Assert.Null(persisted.CustomerDataReviewedAtUtc);
    }

    [Fact]
    public async Task VerifiedInstallationStoresReviewEvidenceAndTimestamp()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var (device, game) = await SeedGameAndDeviceAsync(database);
        var service = new CyberGameService(database, null!, TimeProvider.System);
        const string notes =
            "Checked user profile saves, LocalAppData caches and HKCU writes; no shared ProgramData or public-folder writes observed.";

        var initial = await service.SaveInstallationAsync(
            device.Id,
            game.Id,
            CreateRequest(customerDataIsolationVerified: true, reviewNotes: notes),
            CancellationToken.None);
        Assert.NotNull(initial);
        Assert.False(initial.CustomerDataIsolationVerified,
            "A newly configured executable must first be saved before its privacy review can be accepted.");

        var saved = await service.SaveInstallationAsync(
            device.Id,
            game.Id,
            CreateRequest(customerDataIsolationVerified: true, reviewNotes: notes),
            CancellationToken.None);

        Assert.NotNull(saved);
        Assert.True(saved.CustomerDataIsolationVerified);
        Assert.Equal(notes, saved.CustomerDataReviewNotes);
        Assert.NotNull(saved.CustomerDataReviewedAtUtc);
        Assert.True(saved.CustomerDataReviewedAtUtc!.Value <= DateTimeOffset.UtcNow.AddSeconds(5));
    }

    [Fact]
    public async Task RevokingReviewImmediatelyClearsApprovalEvidence()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var (device, game) = await SeedGameAndDeviceAsync(database);
        var service = new CyberGameService(database, null!, TimeProvider.System);
        const string notes =
            "Checked user profile saves, LocalAppData caches and HKCU writes; no shared ProgramData or public-folder writes observed.";

        await service.SaveInstallationAsync(
            device.Id,
            game.Id,
            CreateRequest(customerDataIsolationVerified: false, reviewNotes: null),
            CancellationToken.None);
        await service.SaveInstallationAsync(
            device.Id,
            game.Id,
            CreateRequest(customerDataIsolationVerified: true, reviewNotes: notes),
            CancellationToken.None);

        var revoked = await service.SaveInstallationAsync(
            device.Id,
            game.Id,
            CreateRequest(customerDataIsolationVerified: false, reviewNotes: notes),
            CancellationToken.None);

        Assert.NotNull(revoked);
        Assert.False(revoked.CustomerDataIsolationVerified);
        Assert.Empty(revoked.CustomerDataReviewNotes);
        Assert.Null(revoked.CustomerDataReviewedAtUtc);
    }

    [Fact]
    public async Task ChangingExecutableOrArgumentsRevokesPreviouslyVerifiedReview()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var (device, game) = await SeedGameAndDeviceAsync(database);
        var service = new CyberGameService(database, null!, TimeProvider.System);
        const string notes =
            "Checked user profile saves, LocalAppData caches and HKCU writes; no shared ProgramData or public-folder writes observed.";

        await service.SaveInstallationAsync(
            device.Id,
            game.Id,
            CreateRequest(customerDataIsolationVerified: false, reviewNotes: null),
            CancellationToken.None);
        var approved = await service.SaveInstallationAsync(
            device.Id,
            game.Id,
            CreateRequest(customerDataIsolationVerified: true, reviewNotes: notes),
            CancellationToken.None);
        Assert.True(approved!.CustomerDataIsolationVerified);

        var changedRequest = CreateRequest(customerDataIsolationVerified: true, reviewNotes: notes) with
        {
            Arguments = "--new-data-location"
        };
        var changed = await service.SaveInstallationAsync(
            device.Id,
            game.Id,
            changedRequest,
            CancellationToken.None);

        Assert.NotNull(changed);
        Assert.False(changed.CustomerDataIsolationVerified);
        Assert.Empty(changed.CustomerDataReviewNotes);
        Assert.Null(changed.CustomerDataReviewedAtUtc);
    }

    [Fact]
    public async Task DatabaseRejectsVerifiedInstallationWithoutReviewEvidence()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var (device, game) = await SeedGameAndDeviceAsync(database);
        database.GameInstallations.Add(new CyberGameInstallation
        {
            DeviceId = device.Id,
            GameId = game.Id,
            ExecutablePath = Path.Combine(Environment.SystemDirectory, "notepad.exe"),
            WorkingDirectory = Environment.SystemDirectory,
            CustomerDataIsolationVerified = true,
            CustomerDataReviewNotes = string.Empty,
            CustomerDataReviewedAtUtc = DateTimeOffset.UtcNow
        });

        await Assert.ThrowsAsync<DbUpdateException>(() => database.SaveChangesAsync());
    }

    [Fact]
    public async Task AvailableGamesAndLaunchGrantsExcludeUnreviewedInstallations()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var now = DateTimeOffset.UtcNow;
        var timeSource = new FixedTimeSource(now.ToUnixTimeMilliseconds(), 50_000, 7);
        var device = new CyberDevice
        {
            DeviceCode = "LAUNCH-REVIEW-TEST",
            DisplayName = "Launch Review PC",
            MachineName = "LAUNCH-REVIEW-TEST",
            OperatingSystem = "Windows",
            AgentVersion = "test",
            LauncherVersion = "test",
            SessionCleanupPending = false
        };
        var reviewedGame = new CyberGame
        {
            Name = "Reviewed Game",
            Description = "Approved title",
            Category = "Test",
            IsEnabled = true
        };
        var unreviewedGame = new CyberGame
        {
            Name = "Unreviewed Game",
            Description = "Blocked title",
            Category = "Test",
            IsEnabled = true
        };
        database.Devices.Add(device);
        database.Games.AddRange(reviewedGame, unreviewedGame);
        database.Sessions.Add(new CyberSession
        {
            Device = device,
            Status = CyberSessionStatus.Running,
            StartedAtUtc = now,
            LastResumedAtUtc = now,
            AccumulatedActiveMilliseconds = 0,
            HourlyRateMinor = 100,
            MinimumChargeMinor = 0,
            RoundingBucketMilliseconds = 60_000,
            RoundingMode = "Nearest",
            RunningSinceWallMilliseconds = timeSource.WallMilliseconds,
            RunningSinceMonotonicMilliseconds = timeSource.MonotonicMilliseconds,
            RunningSinceBootId = timeSource.BootId
        });
        database.GameInstallations.AddRange(
            new CyberGameInstallation
            {
                Device = device,
                Game = reviewedGame,
                ExecutablePath = Path.Combine(Environment.SystemDirectory, "notepad.exe"),
                WorkingDirectory = Environment.SystemDirectory,
                CustomerDataIsolationVerified = true,
                CustomerDataReviewNotes =
                    "Checked user profile, LocalAppData and HKCU; no shared machine-wide save/cache paths observed.",
                CustomerDataReviewedAtUtc = now
            },
            new CyberGameInstallation
            {
                Device = device,
                Game = unreviewedGame,
                ExecutablePath = Path.Combine(Environment.SystemDirectory, "write.exe"),
                WorkingDirectory = Environment.SystemDirectory,
                CustomerDataIsolationVerified = false
            });
        await database.SaveChangesAsync();

        var sessions = new CyberSessionService(database, timeSource, TimeProvider.System);
        var service = new CyberGameService(database, sessions, TimeProvider.System);

        var available = await service.GetAvailableGamesForDeviceAsync(device.Id, CancellationToken.None);
        var onlyAvailable = Assert.Single(available);
        Assert.Equal(reviewedGame.Id, onlyAvailable.GameId);

        var reviewedGrant = await service.AuthorizeLaunchAsync(
            device.Id, reviewedGame.Id, CancellationToken.None);
        Assert.NotNull(reviewedGrant);
        Assert.True(reviewedGrant.CustomerDataIsolationVerified);

        var blockedGrant = await service.AuthorizeLaunchAsync(
            device.Id, unreviewedGame.Id, CancellationToken.None);
        Assert.Null(blockedGrant);
    }

    private static async Task<(CyberDevice Device, CyberGame Game)> SeedGameAndDeviceAsync(
        CyberDbContext database)
    {
        var device = new CyberDevice
        {
            DeviceCode = "REVIEW-TEST",
            DisplayName = "Review Test PC",
            MachineName = "REVIEW-TEST",
            OperatingSystem = "Windows",
            AgentVersion = "test",
            LauncherVersion = "test",
            SessionCleanupPending = false
        };
        var game = new CyberGame
        {
            Name = "Privacy Review Test",
            Description = "Test title",
            Category = "Test",
            IsEnabled = true
        };
        database.Devices.Add(device);
        database.Games.Add(game);
        await database.SaveChangesAsync();
        return (device, game);
    }

    private sealed class FixedTimeSource(long wallMilliseconds, long monotonicMilliseconds, long bootId)
        : ITimeSource
    {
        public long WallMilliseconds { get; } = wallMilliseconds;
        public long MonotonicMilliseconds { get; } = monotonicMilliseconds;
        public long BootId { get; } = bootId;
    }

    private static SaveCyberGameInstallationRequest CreateRequest(
        bool customerDataIsolationVerified,
        string? reviewNotes) =>
        new(
            ExecutablePath: Path.Combine(Environment.SystemDirectory, "notepad.exe"),
            WorkingDirectory: Environment.SystemDirectory,
            Arguments: string.Empty,
            IsEnabled: true,
            CustomerDataIsolationVerified: customerDataIsolationVerified,
            CustomerDataReviewNotes: reviewNotes);
}
