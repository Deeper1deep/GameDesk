using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;
using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Options;

namespace GameDesk.Cyber.Server.Services;

public sealed class GameDepotStorage
{
    public GameDepotStorage(string rootPath)
    {
        if (string.IsNullOrWhiteSpace(rootPath))
            throw new ArgumentException("Game Depot storage path is required.", nameof(rootPath));

        RootPath = Path.GetFullPath(rootPath);
        Directory.CreateDirectory(RootPath);
    }

    public string RootPath { get; }

    public string GetPackagePath(Guid gameId, string packageFileName)
    {
        var gameDirectory = Path.GetFullPath(Path.Combine(RootPath, gameId.ToString("N")));
        var path = Path.GetFullPath(Path.Combine(gameDirectory, packageFileName));
        if (!path.StartsWith(gameDirectory + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase))
            throw new InvalidOperationException("The Game Depot package path is invalid.");
        return path;
    }
}

public sealed record GameFileManifestEntry(string RelativePath, long Length, string Sha256);

public sealed record CyberGameReleaseView(
    Guid ReleaseId,
    Guid GameId,
    string GameName,
    string Version,
    string Channel,
    long PackageSizeBytes,
    string PackageSha256,
    int FileCount,
    DateTimeOffset CreatedAtUtc);

public sealed record CyberGameDeploymentView(
    Guid DeploymentId,
    Guid ReleaseId,
    Guid DeviceId,
    string DeviceName,
    string GameName,
    string Version,
    string Status,
    int AttemptCount,
    string? ResultMessage,
    DateTimeOffset CreatedAtUtc,
    DateTimeOffset UpdatedAtUtc,
    DateTimeOffset? CompletedAtUtc);

public sealed record AgentGameDeployment(
    Guid DeploymentId,
    Guid GameId,
    string GameName,
    string Version,
    string PackageSha256,
    long PackageSizeBytes,
    int AttemptCount,
    string InstallRootPath,
    string ExecutablePath,
    IReadOnlyList<GameFileManifestEntry> Files);

public sealed record DeployCyberGameReleaseRequest(IReadOnlyList<Guid>? DeviceIds);
public sealed record CompleteCyberGameDeploymentRequest(bool Succeeded, string? ResultMessage);

public sealed class GameDepotOptions
{
    public int MaxConcurrentDownloads { get; set; } = 16;
    public int SafeMaxConcurrentDownloads => Math.Clamp(MaxConcurrentDownloads, 1, 256);
}

public sealed class CyberGameDepotService(
    CyberDbContext database,
    GameDepotStorage storage,
    TimeProvider timeProvider,
    IOptions<GameDepotOptions> depotOptions)
{
    private static readonly Regex VersionPattern = new(
        "^[A-Za-z0-9][A-Za-z0-9._+-]{0,63}$",
        RegexOptions.CultureInvariant | RegexOptions.Compiled);

    private const long MaximumPackageBytes = 20L * 1024 * 1024 * 1024;
    private const long MaximumExpandedBytes = 80L * 1024 * 1024 * 1024;
    private const int MaximumFileCount = 40_000;
    private const int MaximumRelativePathLength = 240;
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);

    public async Task<CyberGameReleaseView?> CreateReleaseAsync(
        Guid gameId,
        string version,
        string channel,
        Stream packageStream,
        long declaredLength,
        CancellationToken cancellationToken)
    {
        version = version?.Trim() ?? string.Empty;
        channel = channel?.Trim().ToLowerInvariant() ?? "stable";
        if (gameId == Guid.Empty || !VersionPattern.IsMatch(version) ||
            channel is not ("stable" or "beta" or "test") ||
            declaredLength <= 0 || declaredLength > MaximumPackageBytes)
            throw new ArgumentException("Game release metadata or package size is invalid.");

        var game = await database.Games.AsNoTracking()
            .SingleOrDefaultAsync(x => x.Id == gameId, cancellationToken);
        if (game is null)
            return null;

        if (await database.GameReleases.AnyAsync(
                x => x.GameId == gameId && x.Version == version && x.Channel == channel,
                cancellationToken))
            throw new InvalidOperationException("This game version already exists in the selected channel.");

        var gameDirectory = Path.Combine(storage.RootPath, gameId.ToString("N"));
        Directory.CreateDirectory(gameDirectory);
        var temporaryPath = Path.Combine(gameDirectory, $".upload-{Guid.NewGuid():N}.tmp");
        var releaseId = Guid.NewGuid();
        var packageFileName = $"{releaseId:N}.zip";
        var finalPath = storage.GetPackagePath(gameId, packageFileName);
        var movedPackage = false;

        try
        {
            string packageSha256;
            long copiedBytes = 0;
            using (var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256))
            await using (var output = new FileStream(
                temporaryPath, FileMode.CreateNew, FileAccess.Write, FileShare.None,
                128 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan))
            {
                var buffer = new byte[128 * 1024];
                while (true)
                {
                    var read = await packageStream.ReadAsync(buffer, cancellationToken);
                    if (read == 0)
                        break;

                    copiedBytes += read;
                    if (copiedBytes > MaximumPackageBytes)
                        throw new InvalidDataException("The uploaded game package exceeds the 20 GB limit.");

                    hash.AppendData(buffer, 0, read);
                    await output.WriteAsync(buffer.AsMemory(0, read), cancellationToken);
                }

                await output.FlushAsync(cancellationToken);
                packageSha256 = Convert.ToHexString(hash.GetHashAndReset());
            }

            if (copiedBytes != declaredLength)
                throw new InvalidDataException("The uploaded package length changed during transfer.");

            var files = await BuildManifestAsync(temporaryPath, cancellationToken);
            if (files.Count == 0)
                throw new InvalidDataException("The game package contains no files.");

            File.Move(temporaryPath, finalPath);
            movedPackage = true;

            var release = new CyberGameRelease
            {
                Id = releaseId,
                GameId = gameId,
                Version = version,
                Channel = channel,
                PackageFileName = packageFileName,
                PackageSha256 = packageSha256,
                PackageSizeBytes = copiedBytes,
                ManifestJson = JsonSerializer.Serialize(files, JsonOptions),
                CreatedAtUtc = timeProvider.GetUtcNow()
            };

            database.GameReleases.Add(release);
            await database.SaveChangesAsync(cancellationToken);
            return ToReleaseView(release, game.Name, files.Count);
        }
        catch
        {
            TryDelete(temporaryPath);
            if (movedPackage)
                TryDelete(finalPath);
            throw;
        }
    }

    public async Task<IReadOnlyList<CyberGameReleaseView>> GetReleasesAsync(
        Guid gameId,
        CancellationToken cancellationToken)
    {
        var releases = await database.GameReleases.AsNoTracking()
            .Include(x => x.Game)
            .Where(x => x.GameId == gameId)
            .ToListAsync(cancellationToken);

        return releases
            .OrderByDescending(x => x.CreatedAtUtc)
            .Select(x => ToReleaseView(
                x, x.Game.Name, DeserializeManifest(x.ManifestJson).Count))
            .ToList();
    }

    public async Task<IReadOnlyList<CyberGameDeploymentView>> GetDeploymentsAsync(
        Guid gameId,
        CancellationToken cancellationToken)
    {
        var deployments = await database.GameDeployments.AsNoTracking()
            .Include(x => x.Release)
            .ThenInclude(x => x.Game)
            .Include(x => x.Device)
            .Where(x => x.Release.GameId == gameId)
            .ToListAsync(cancellationToken);

        return deployments
            .OrderByDescending(x => x.CreatedAtUtc)
            .Select(ToDeploymentView)
            .ToList();
    }

    public async Task<IReadOnlyList<CyberGameDeploymentView>> DeployReleaseAsync(
        Guid gameId,
        Guid releaseId,
        IReadOnlyList<Guid>? requestedDeviceIds,
        CancellationToken cancellationToken)
    {
        var release = await database.GameReleases.Include(x => x.Game)
            .SingleOrDefaultAsync(x => x.Id == releaseId && x.GameId == gameId, cancellationToken);
        if (release is null)
            throw new InvalidOperationException("The selected game release was not found.");

        var installations = await database.GameInstallations.AsNoTracking()
            .Include(x => x.Device)
            .Where(x => x.GameId == gameId && x.IsEnabled && x.Device.IsEnabled)
            .ToListAsync(cancellationToken);

        var available = installations.ToDictionary(x => x.DeviceId);
        var targetIds = requestedDeviceIds is { Count: > 0 }
            ? requestedDeviceIds.Distinct().ToArray()
            : available.Keys.ToArray();

        if (targetIds.Length == 0)
            throw new InvalidOperationException("No enabled PC has an installation configured for this game.");

        if (targetIds.Any(id => !available.ContainsKey(id)))
            throw new InvalidOperationException("Every target PC must have this game installed and enabled.");

        var now = timeProvider.GetUtcNow();
        foreach (var deviceId in targetIds)
        {
            var deployment = await database.GameDeployments.SingleOrDefaultAsync(
                x => x.ReleaseId == releaseId && x.DeviceId == deviceId,
                cancellationToken);

            if (deployment is null)
            {
                database.GameDeployments.Add(new CyberGameDeployment
                {
                    ReleaseId = releaseId,
                    DeviceId = deviceId,
                    Status = CyberGameDeploymentStatus.Queued,
                    CreatedAtUtc = now,
                    UpdatedAtUtc = now
                });
                continue;
            }

            // A live deployment on one PC must not block queueing the release for
            // other PCs. Leave its lease untouched; an expired lease is isolated
            // to that device and made eligible for retry.
            if (deployment.Status == CyberGameDeploymentStatus.Downloading &&
                deployment.LeaseExpiresAtUtc is not null &&
                deployment.LeaseExpiresAtUtc > now)
                continue;

            var previousAttemptTimedOut =
                deployment.Status == CyberGameDeploymentStatus.Downloading;
            deployment.Status = CyberGameDeploymentStatus.Queued;
            if (!previousAttemptTimedOut)
                deployment.AttemptCount = 0;
            deployment.LeaseExpiresAtUtc = null;
            deployment.ResultMessage = previousAttemptTimedOut
                ? "Previous deployment attempt timed out; queued for retry."
                : null;
            deployment.CompletedAtUtc = null;
            deployment.UpdatedAtUtc = now;
        }

        await database.SaveChangesAsync(cancellationToken);
        return await GetDeploymentsForReleaseAsync(releaseId, cancellationToken);
    }

    public async Task<AgentGameDeployment?> ClaimNextDeploymentAsync(
        Guid deviceId,
        CancellationToken cancellationToken)
    {
        var now = timeProvider.GetUtcNow();

        // Never modify game files while a customer is using this PC. Session start
        // also checks the active deployment lease to close the race in the other direction.
        var hasOpenSession = await database.Sessions.AnyAsync(
            x => x.DeviceId == deviceId &&
                 (x.Status == CyberSessionStatus.Running || x.Status == CyberSessionStatus.Paused),
            cancellationToken);
        if (hasOpenSession)
            return null;

        await using var transaction = await database.Database.BeginTransactionAsync(
            System.Data.IsolationLevel.Serializable, cancellationToken);

        var stillHasOpenSession = await database.Sessions.AnyAsync(
            x => x.DeviceId == deviceId &&
                 (x.Status == CyberSessionStatus.Running || x.Status == CyberSessionStatus.Paused),
            cancellationToken);
        if (stillHasOpenSession)
        {
            await transaction.CommitAsync(cancellationToken);
            return null;
        }

        var downloadingLeases = await database.GameDeployments.AsNoTracking()
            .Where(x => x.Status == CyberGameDeploymentStatus.Downloading)
            .Select(x => x.LeaseExpiresAtUtc)
            .ToListAsync(cancellationToken);
        var activeTransfers = downloadingLeases.Count(lease => lease is not null && lease > now);
        // A small bounded server-side fan-out protects a single shop server and disk
        // from 50 PCs opening large package downloads at the same instant.
        if (activeTransfers >= depotOptions.Value.SafeMaxConcurrentDownloads)
        {
            await transaction.CommitAsync(cancellationToken);
            return null;
        }

        var deviceDeployments = await database.GameDeployments
            .Include(x => x.Release)
            .ThenInclude(x => x.Game)
            .Where(x => x.DeviceId == deviceId &&
                (x.Status == CyberGameDeploymentStatus.Queued ||
                 x.Status == CyberGameDeploymentStatus.Downloading))
            .ToListAsync(cancellationToken);

        // SQLite cannot translate DateTimeOffset comparisons or ordering. The
        // device-scoped result is small, so lease expiry and FIFO are evaluated in memory.
        var deployment = deviceDeployments
            .Where(x => x.Status == CyberGameDeploymentStatus.Queued ||
                        (x.LeaseExpiresAtUtc is not null && x.LeaseExpiresAtUtc <= now))
            .OrderBy(x => x.CreatedAtUtc)
            .FirstOrDefault();

        if (deployment is null)
        {
            await transaction.CommitAsync(cancellationToken);
            return null;
        }

        var installation = await database.GameInstallations.AsNoTracking()
            .SingleOrDefaultAsync(
                x => x.DeviceId == deviceId &&
                     x.GameId == deployment.Release.GameId &&
                     x.IsEnabled,
                cancellationToken);

        if (installation is null)
        {
            deployment.Status = CyberGameDeploymentStatus.Failed;
            deployment.ResultMessage = "No enabled local installation is configured for this PC.";
            deployment.CompletedAtUtc = now;
            deployment.LeaseExpiresAtUtc = null;
            deployment.UpdatedAtUtc = now;
            await database.SaveChangesAsync(cancellationToken);
            await transaction.CommitAsync(cancellationToken);
            return null;
        }

        if (deployment.Status == CyberGameDeploymentStatus.Downloading)
            deployment.ResultMessage = "Previous deployment attempt timed out; retry started.";

        deployment.Status = CyberGameDeploymentStatus.Downloading;
        deployment.AttemptCount++;
        // Bound the lease so a disconnected or wedged agent cannot hold this
        // device's deployment indefinitely. Partial downloads resume on retry.
        deployment.LeaseExpiresAtUtc = now.AddMinutes(15);
        deployment.UpdatedAtUtc = now;

        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);

        return new AgentGameDeployment(
            deployment.Id,
            deployment.Release.GameId,
            deployment.Release.Game.Name,
            deployment.Release.Version,
            deployment.Release.PackageSha256,
            deployment.Release.PackageSizeBytes,
            deployment.AttemptCount,
            installation.WorkingDirectory,
            installation.ExecutablePath,
            DeserializeManifest(deployment.Release.ManifestJson));
    }

    public async Task<bool> RenewDeploymentLeaseAsync(
        Guid deviceId,
        Guid deploymentId,
        CancellationToken cancellationToken)
    {
        var now = timeProvider.GetUtcNow();
        var deployment = await database.GameDeployments.SingleOrDefaultAsync(
            x => x.Id == deploymentId && x.DeviceId == deviceId,
            cancellationToken);
        if (deployment is null || deployment.Status != CyberGameDeploymentStatus.Downloading ||
            deployment.LeaseExpiresAtUtc is null || deployment.LeaseExpiresAtUtc <= now)
            return false;

        deployment.LeaseExpiresAtUtc = now.AddMinutes(15);
        deployment.UpdatedAtUtc = now;
        await database.SaveChangesAsync(cancellationToken);
        return true;
    }

    public async Task<string?> GetAuthorizedPackagePathAsync(
        Guid deviceId,
        Guid deploymentId,
        CancellationToken cancellationToken)
    {
        var deployment = await database.GameDeployments.AsNoTracking()
            .Include(x => x.Release)
            .SingleOrDefaultAsync(
                x => x.Id == deploymentId &&
                     x.DeviceId == deviceId &&
                     x.Status == CyberGameDeploymentStatus.Downloading,
                cancellationToken);
        if (deployment?.LeaseExpiresAtUtc is null ||
            deployment.LeaseExpiresAtUtc <= timeProvider.GetUtcNow())
            return null;

        var path = storage.GetPackagePath(deployment.Release.GameId, deployment.Release.PackageFileName);
        return File.Exists(path) ? path : null;
    }

    public async Task<bool> CompleteDeploymentAsync(
        Guid deviceId,
        Guid deploymentId,
        CompleteCyberGameDeploymentRequest request,
        CancellationToken cancellationToken)
    {
        var deployment = await database.GameDeployments
            .Include(x => x.Release)
            .SingleOrDefaultAsync(
                x => x.Id == deploymentId && x.DeviceId == deviceId,
                cancellationToken);
        if (deployment is null || deployment.Status != CyberGameDeploymentStatus.Downloading ||
            deployment.LeaseExpiresAtUtc is null || deployment.LeaseExpiresAtUtc <= timeProvider.GetUtcNow())
            return false;

        deployment.Status = request.Succeeded
            ? CyberGameDeploymentStatus.Completed
            : CyberGameDeploymentStatus.Failed;
        deployment.ResultMessage = SanitizeResultMessage(request.ResultMessage);
        deployment.CompletedAtUtc = timeProvider.GetUtcNow();
        deployment.LeaseExpiresAtUtc = null;
        deployment.UpdatedAtUtc = deployment.CompletedAtUtc.Value;

        if (request.Succeeded)
        {
            // A different package version can introduce new save/cache paths. The
            // previous version's privacy approval must never authorize the new build.
            var installation = await database.GameInstallations.SingleOrDefaultAsync(
                x => x.DeviceId == deviceId && x.GameId == deployment.Release.GameId,
                cancellationToken);
            if (installation is not null)
            {
                installation.CustomerDataIsolationVerified = false;
                installation.CustomerDataReviewNotes = string.Empty;
                installation.CustomerDataReviewedAtUtc = null;
                installation.UpdatedAtUtc = deployment.CompletedAtUtc.Value;
            }
        }

        await database.SaveChangesAsync(cancellationToken);
        return true;
    }

    public async Task<bool> DeferDeploymentAsync(
        Guid deviceId,
        Guid deploymentId,
        string? reason,
        CancellationToken cancellationToken)
    {
        var deployment = await database.GameDeployments.SingleOrDefaultAsync(
            x => x.Id == deploymentId && x.DeviceId == deviceId,
            cancellationToken);
        if (deployment is null || deployment.Status != CyberGameDeploymentStatus.Downloading ||
            deployment.LeaseExpiresAtUtc is null || deployment.LeaseExpiresAtUtc <= timeProvider.GetUtcNow())
            return false;

        deployment.Status = CyberGameDeploymentStatus.Queued;
        deployment.ResultMessage = SanitizeResultMessage(reason);
        deployment.LeaseExpiresAtUtc = null;
        deployment.UpdatedAtUtc = timeProvider.GetUtcNow();
        await database.SaveChangesAsync(cancellationToken);
        return true;
    }

    private async Task<IReadOnlyList<CyberGameDeploymentView>> GetDeploymentsForReleaseAsync(
        Guid releaseId,
        CancellationToken cancellationToken)
    {
        var deployments = await database.GameDeployments.AsNoTracking()
            .Include(x => x.Release).ThenInclude(x => x.Game)
            .Include(x => x.Device)
            .Where(x => x.ReleaseId == releaseId)
            .OrderBy(x => x.Device.DisplayName)
            .ToListAsync(cancellationToken);
        return deployments.Select(ToDeploymentView).ToList();
    }

    private static async Task<IReadOnlyList<GameFileManifestEntry>> BuildManifestAsync(
        string packagePath,
        CancellationToken cancellationToken)
    {
        await using var input = new FileStream(
            packagePath, FileMode.Open, FileAccess.Read, FileShare.Read,
            128 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
        using var archive = new ZipArchive(input, ZipArchiveMode.Read, leaveOpen: false);
        var manifest = new List<GameFileManifestEntry>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        long expandedBytes = 0;

        foreach (var entry in archive.Entries)
        {
            cancellationToken.ThrowIfCancellationRequested();
            if (entry.FullName.EndsWith("/", StringComparison.Ordinal) ||
                entry.FullName.EndsWith("\\", StringComparison.Ordinal))
                continue;

            var relativePath = NormalizeRelativePath(entry.FullName);
            if (!seen.Add(relativePath))
                throw new InvalidDataException($"The package contains duplicate file path '{relativePath}'.");

            var unixFileType = (entry.ExternalAttributes >> 16) & 0xF000;
            if (unixFileType == 0xA000)
                throw new InvalidDataException("Symbolic links are not allowed in game packages.");

            if (entry.Length < 0 || entry.Length > MaximumExpandedBytes)
                throw new InvalidDataException("A game package entry has an invalid expanded size.");

            expandedBytes = checked(expandedBytes + entry.Length);
            if (expandedBytes > MaximumExpandedBytes || manifest.Count >= MaximumFileCount)
                throw new InvalidDataException("The game package exceeds the expanded size or file count limit.");

            await using var stream = entry.Open();
            using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            var buffer = new byte[128 * 1024];
            long length = 0;
            while (true)
            {
                var read = await stream.ReadAsync(buffer, cancellationToken);
                if (read == 0)
                    break;
                length = checked(length + read);
                if (length > entry.Length || length > MaximumExpandedBytes)
                    throw new InvalidDataException("A game package entry expanded beyond its declared size.");
                hash.AppendData(buffer, 0, read);
            }

            if (length != entry.Length)
                throw new InvalidDataException("A game package entry has an inconsistent length.");

            manifest.Add(new GameFileManifestEntry(
                relativePath, length, Convert.ToHexString(hash.GetHashAndReset())));
        }

        return manifest;
    }

    public static string NormalizeRelativePath(string value)
    {
        if (string.IsNullOrWhiteSpace(value))
            throw new InvalidDataException("The game package contains an empty file path.");

        var normalized = value.Replace('\\', '/');
        if (normalized.Length > MaximumRelativePathLength ||
            normalized.StartsWith("/", StringComparison.Ordinal) ||
            normalized.Contains(':') ||
            normalized.Any(char.IsControl))
            throw new InvalidDataException("A game package contains an unsafe file path.");

        var parts = normalized.Split('/');
        if (parts[0].Equals("__gamedesk_metadata__", StringComparison.OrdinalIgnoreCase) ||
            parts.Any(part => part.Length == 0 || part is "." or ".." ||
                              part.EndsWith(".", StringComparison.Ordinal) ||
                              part.EndsWith(" ", StringComparison.Ordinal) ||
                              part.Any(c => "<>|?*\"".Contains(c))))
            throw new InvalidDataException("A game package contains an unsafe file path.");

        var reservedNames = new HashSet<string>(
            ["CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5",
             "COM6", "COM7", "COM8", "COM9", "LPT1", "LPT2", "LPT3", "LPT4",
             "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"],
            StringComparer.OrdinalIgnoreCase);

        if (parts.Any(part => reservedNames.Contains(Path.GetFileNameWithoutExtension(part))))
            throw new InvalidDataException("The game package contains a reserved Windows file name.");

        return string.Join('/', parts);
    }

    private static IReadOnlyList<GameFileManifestEntry> DeserializeManifest(string json) =>
        JsonSerializer.Deserialize<List<GameFileManifestEntry>>(json, JsonOptions)
        ?? throw new InvalidDataException("The stored game release manifest is invalid.");

    private static CyberGameReleaseView ToReleaseView(
        CyberGameRelease release, string gameName, int fileCount) =>
        new(release.Id, release.GameId, gameName, release.Version, release.Channel,
            release.PackageSizeBytes, release.PackageSha256, fileCount, release.CreatedAtUtc);

    private static CyberGameDeploymentView ToDeploymentView(CyberGameDeployment deployment) =>
        new(deployment.Id, deployment.ReleaseId, deployment.DeviceId, deployment.Device.DisplayName,
            deployment.Release.Game.Name, deployment.Release.Version, deployment.Status.ToString(),
            deployment.AttemptCount, deployment.ResultMessage, deployment.CreatedAtUtc,
            deployment.UpdatedAtUtc, deployment.CompletedAtUtc);

    private static string? SanitizeResultMessage(string? message)
    {
        if (string.IsNullOrWhiteSpace(message))
            return null;
        var safe = new string(message.Where(c => !char.IsControl(c)).Take(240).ToArray());
        return string.IsNullOrWhiteSpace(safe) ? null : safe;
    }

    private static void TryDelete(string path)
    {
        try
        {
            if (File.Exists(path))
                File.Delete(path);
        }
        catch (IOException)
        {
        }
        catch (UnauthorizedAccessException)
        {
        }
    }
}
