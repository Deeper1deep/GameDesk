using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using GameDesk.Cyber.Server.Services;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Xunit;

namespace GameDesk.Cyber.Server.Tests;

public sealed class CyberGameDepotDeploymentResilienceTests
{
    [Fact]
    public async Task ActiveDeploymentOnOneDeviceDoesNotBlockOtherDevicesFromBeingQueued()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var now = new DateTimeOffset(2026, 12, 18, 12, 0, 0, TimeSpan.Zero);
        var clock = new TestTimeProvider(now);
        var seeded = await SeedAsync(database, now);
        var service = CreateService(database, clock);

        var deployments = await service.DeployReleaseAsync(
            seeded.Game.Id, seeded.Release.Id, null, CancellationToken.None);

        Assert.Equal(2, deployments.Count);
        var hung = await database.GameDeployments.SingleAsync(x => x.DeviceId == seeded.HungDevice.Id);
        var available = await database.GameDeployments.SingleAsync(x => x.DeviceId == seeded.AvailableDevice.Id);
        Assert.Equal(CyberGameDeploymentStatus.Downloading, hung.Status);
        Assert.Equal(now.AddMinutes(10), hung.LeaseExpiresAtUtc);
        Assert.Equal(CyberGameDeploymentStatus.Queued, available.Status);
    }

    [Fact]
    public async Task ExpiredDeviceLeaseIsRecordedAndRetriedWithoutResettingAttemptHistory()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var now = new DateTimeOffset(2026, 12, 18, 12, 0, 0, TimeSpan.Zero);
        var clock = new TestTimeProvider(now);
        var seeded = await SeedAsync(database, now);
        var expired = await database.GameDeployments.SingleAsync(x => x.DeviceId == seeded.HungDevice.Id);
        expired.LeaseExpiresAtUtc = now.AddSeconds(-1);
        expired.AttemptCount = 2;
        await database.SaveChangesAsync();
        var service = CreateService(database, clock);

        var deployments = await service.DeployReleaseAsync(
            seeded.Game.Id, seeded.Release.Id, null, CancellationToken.None);

        Assert.Equal(2, deployments.Count);
        var queued = await database.GameDeployments.SingleAsync(x => x.DeviceId == seeded.HungDevice.Id);
        Assert.Equal(CyberGameDeploymentStatus.Queued, queued.Status);
        Assert.Equal(2, queued.AttemptCount);
        Assert.Contains("timed out", queued.ResultMessage, StringComparison.OrdinalIgnoreCase);
        Assert.Null(queued.LeaseExpiresAtUtc);

        var retry = await service.ClaimNextDeploymentAsync(seeded.HungDevice.Id, CancellationToken.None);
        Assert.NotNull(retry);
        var retriedDeployment = await database.GameDeployments.SingleAsync(x => x.Id == retry!.DeploymentId);
        Assert.Equal(3, retriedDeployment.AttemptCount);
        Assert.Equal(CyberGameDeploymentStatus.Downloading, retriedDeployment.Status);
        Assert.Equal(now.AddMinutes(15), retriedDeployment.LeaseExpiresAtUtc);
    }

    private static CyberGameDepotService CreateService(CyberDbContext database, TimeProvider clock) =>
        new(database,
            new GameDepotStorage(Path.Combine(Path.GetTempPath(), "GameDeskDepotResilienceTests", Guid.NewGuid().ToString("N"))),
            clock);

    private static async Task<(CyberGame Game, CyberGameRelease Release, CyberDevice HungDevice, CyberDevice AvailableDevice)> SeedAsync(
        CyberDbContext database,
        DateTimeOffset now)
    {
        var game = new CyberGame { Name = "Deployment resilience test", Description = "Test", Category = "Test" };
        var hungDevice = CreateDevice("DEPOT-HUNG");
        var availableDevice = CreateDevice("DEPOT-AVAILABLE");
        var release = new CyberGameRelease
        {
            Game = game,
            Version = "3.0.0",
            Channel = "stable",
            PackageFileName = "release.zip",
            PackageSha256 = new string('B', 64),
            PackageSizeBytes = 1024,
            ManifestJson = "[]",
            CreatedAtUtc = now
        };

        database.Games.Add(game);
        database.Devices.AddRange(hungDevice, availableDevice);
        database.GameReleases.Add(release);
        foreach (var device in new[] { hungDevice, availableDevice })
        {
            database.GameInstallations.Add(new CyberGameInstallation
            {
                Game = game,
                Device = device,
                ExecutablePath = Path.Combine(Environment.SystemDirectory, "notepad.exe"),
                WorkingDirectory = Environment.SystemDirectory,
                IsEnabled = true
            });
        }

        database.GameDeployments.Add(new CyberGameDeployment
        {
            Release = release,
            Device = hungDevice,
            Status = CyberGameDeploymentStatus.Downloading,
            AttemptCount = 1,
            CreatedAtUtc = now.AddMinutes(-1),
            UpdatedAtUtc = now.AddMinutes(-1),
            LeaseExpiresAtUtc = now.AddMinutes(10)
        });

        await database.SaveChangesAsync();
        return (game, release, hungDevice, availableDevice);
    }

    private static CyberDevice CreateDevice(string name) => new()
    {
        DeviceCode = name,
        DisplayName = name,
        MachineName = name,
        OperatingSystem = "Windows",
        AgentVersion = "test",
        LauncherVersion = "test",
        SessionCleanupPending = false
    };

    private sealed class TestTimeProvider(DateTimeOffset utcNow) : TimeProvider
    {
        public override DateTimeOffset GetUtcNow() => utcNow;
    }
}
