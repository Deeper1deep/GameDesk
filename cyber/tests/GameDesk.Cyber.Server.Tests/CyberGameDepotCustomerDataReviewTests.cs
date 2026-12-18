using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using GameDesk.Cyber.Server.Services;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Options;
using Xunit;

namespace GameDesk.Cyber.Server.Tests;

public sealed class CyberGameDepotCustomerDataReviewTests
{
    [Fact]
    public async Task SuccessfulDeploymentRevokesPrivacyReviewForThePreviousBuild()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var seeded = await SeedDeploymentAsync(database);
        var service = new CyberGameDepotService(
            database,
            new GameDepotStorage(Path.Combine(Path.GetTempPath(), "GameDeskDepotReviewTests", Guid.NewGuid().ToString("N"))),
            TimeProvider.System,
            Options.Create(new GameDepotOptions()));

        var completed = await service.CompleteDeploymentAsync(
            seeded.Device.Id,
            seeded.Deployment.Id,
            new CompleteCyberGameDeploymentRequest(true, "Installed version 2.0.0."),
            CancellationToken.None);

        Assert.True(completed);
        var installation = await database.GameInstallations.SingleAsync();
        Assert.False(installation.CustomerDataIsolationVerified);
        Assert.Empty(installation.CustomerDataReviewNotes);
        Assert.Null(installation.CustomerDataReviewedAtUtc);
    }

    [Fact]
    public async Task FailedDeploymentKeepsReviewForTheStillInstalledPreviousBuild()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var seeded = await SeedDeploymentAsync(database);
        var service = new CyberGameDepotService(
            database,
            new GameDepotStorage(Path.Combine(Path.GetTempPath(), "GameDeskDepotReviewTests", Guid.NewGuid().ToString("N"))),
            TimeProvider.System,
            Options.Create(new GameDepotOptions()));

        var completed = await service.CompleteDeploymentAsync(
            seeded.Device.Id,
            seeded.Deployment.Id,
            new CompleteCyberGameDeploymentRequest(false, "Package apply failed; rollback completed."),
            CancellationToken.None);

        Assert.True(completed);
        var installation = await database.GameInstallations.SingleAsync();
        Assert.True(installation.CustomerDataIsolationVerified);
        Assert.Contains("HKCU", installation.CustomerDataReviewNotes);
        Assert.NotNull(installation.CustomerDataReviewedAtUtc);
    }

    private static async Task<(CyberDevice Device, CyberGameRelease Release, CyberGameDeployment Deployment)> SeedDeploymentAsync(
        CyberDbContext database)
    {
        var now = DateTimeOffset.UtcNow;
        var device = new CyberDevice
        {
            DeviceCode = "DEPOT-REVIEW-TEST",
            DisplayName = "Depot Review PC",
            MachineName = "DEPOT-REVIEW-TEST",
            OperatingSystem = "Windows",
            AgentVersion = "test",
            LauncherVersion = "test",
            SessionCleanupPending = false
        };
        var game = new CyberGame
        {
            Name = "Depot Review Test",
            Description = "Test title",
            Category = "Test",
            IsEnabled = true
        };
        var release = new CyberGameRelease
        {
            Game = game,
            Version = "2.0.0",
            Channel = "stable",
            PackageFileName = "release.zip",
            PackageSha256 = new string('A', 64),
            PackageSizeBytes = 1024,
            ManifestJson = "[]",
            CreatedAtUtc = now
        };
        var deployment = new CyberGameDeployment
        {
            Release = release,
            Device = device,
            Status = CyberGameDeploymentStatus.Downloading,
            AttemptCount = 1,
            CreatedAtUtc = now,
            UpdatedAtUtc = now,
            LeaseExpiresAtUtc = now.AddHours(1)
        };
        var installation = new CyberGameInstallation
        {
            Game = game,
            Device = device,
            ExecutablePath = Path.Combine(Environment.SystemDirectory, "notepad.exe"),
            WorkingDirectory = Environment.SystemDirectory,
            Arguments = string.Empty,
            IsEnabled = true,
            CustomerDataIsolationVerified = true,
            CustomerDataReviewNotes =
                "Checked user profile saves, LocalAppData caches and HKCU writes; no shared ProgramData or public-folder writes observed.",
            CustomerDataReviewedAtUtc = now,
            UpdatedAtUtc = now
        };

        database.Devices.Add(device);
        database.Games.Add(game);
        database.GameReleases.Add(release);
        database.GameDeployments.Add(deployment);
        database.GameInstallations.Add(installation);
        await database.SaveChangesAsync();

        return (device, release, deployment);
    }
}
