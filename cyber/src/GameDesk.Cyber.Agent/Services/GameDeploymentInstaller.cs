using System.Diagnostics;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json;
using GameDesk.Cyber.Agent.Models;

namespace GameDesk.Cyber.Agent.Services;

public sealed class GameDeploymentRollbackException(string message, Exception innerException)
    : Exception(message, innerException)
{
}

public sealed class GameDeploymentInstaller
{
    private const long MaximumExpandedBytes = 80L * 1024 * 1024 * 1024;
    private const int MaximumFileCount = 40_000;
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);

    public async Task InstallAsync(
        AgentIdentity identity,
        AgentGameDeployment deployment,
        AgentApiClient api,
        CancellationToken cancellationToken)
    {
        if (identity.DeviceId == Guid.Empty || deployment.DeploymentId == Guid.Empty ||
            deployment.GameId == Guid.Empty || deployment.Files.Count is 0 or > MaximumFileCount ||
            deployment.PackageSizeBytes <= 0 || deployment.PackageSizeBytes > 20L * 1024 * 1024 * 1024 ||
            deployment.PackageSha256.Length != 64)
            throw new InvalidDataException("The Game Depot deployment metadata is invalid.");

        var installRoot = ValidateInstallRoot(deployment.InstallRootPath, deployment.ExecutablePath);
        var localRoot = GetLocalDeploymentRoot();
        var downloadDirectory = Path.Combine(localRoot, "downloads");
        var stagingDirectory = Path.Combine(localRoot, "staging", deployment.DeploymentId.ToString("N"));
        var backupDirectory = Path.Combine(localRoot, "backups", deployment.DeploymentId.ToString("N"), $"{DateTimeOffset.UtcNow:yyyyMMddHHmmssfff}-{Guid.NewGuid():N}");
        Directory.CreateDirectory(downloadDirectory);
        Directory.CreateDirectory(Path.Combine(localRoot, "staging"));
        Directory.CreateDirectory(Path.Combine(localRoot, "backups"));

        var packagePath = Path.Combine(downloadDirectory, $"{deployment.DeploymentId:N}.zip");
        var packagePartPath = packagePath + ".part";

        var preserveBackup = false;
        try
        {
            await api.DownloadGameDeploymentPackageAsync(
                identity, deployment.DeploymentId, packagePartPath,
                deployment.PackageSizeBytes, cancellationToken);

            var packageHash = await HashFileAsync(packagePartPath, cancellationToken);
            if (!string.Equals(packageHash, deployment.PackageSha256, StringComparison.OrdinalIgnoreCase))
            {
                TryDeleteFile(packagePartPath);
                throw new InvalidDataException("The downloaded game package failed its SHA-256 integrity check.");
            }

            File.Move(packagePartPath, packagePath, overwrite: true);
            await ExtractAndVerifyAsync(packagePath, stagingDirectory, deployment.Files, cancellationToken);
            ApplyVerifiedFiles(
                installRoot, stagingDirectory, backupDirectory, localRoot,
                identity.DeviceId, deployment, cancellationToken);

            TryDeleteFile(packagePath);
        }
        catch (GameDeploymentRollbackException)
        {
            preserveBackup = true;
            throw;
        }
        finally
        {
            TryDeleteFile(packagePath);
            // Keep an incomplete .part file so the next leased attempt can resume with HTTP Range.
            TryDeleteDirectory(stagingDirectory);
            if (!preserveBackup)
                TryDeleteDirectory(backupDirectory);
        }
    }

    private static async Task ExtractAndVerifyAsync(
        string packagePath,
        string stagingDirectory,
        IReadOnlyList<AgentGameFileManifestEntry> expectedFiles,
        CancellationToken cancellationToken)
    {
        Directory.CreateDirectory(stagingDirectory);
        var expected = new Dictionary<string, AgentGameFileManifestEntry>(StringComparer.OrdinalIgnoreCase);

        foreach (var file in expectedFiles)
        {
            var normalized = NormalizeRelativePath(file.RelativePath);
            if (file.Length < 0 || file.Sha256.Length != 64 ||
                !expected.TryAdd(normalized, file))
                throw new InvalidDataException("The server manifest contains invalid or duplicate file entries.");
        }

        long expanded = 0;
        var found = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        await using var input = new FileStream(
            packagePath, FileMode.Open, FileAccess.Read, FileShare.Read,
            128 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
        using var archive = new ZipArchive(input, ZipArchiveMode.Read, leaveOpen: false);

        foreach (var entry in archive.Entries)
        {
            cancellationToken.ThrowIfCancellationRequested();
            if (entry.FullName.EndsWith("/", StringComparison.Ordinal) ||
                entry.FullName.EndsWith("\\", StringComparison.Ordinal))
                continue;

            var relative = NormalizeRelativePath(entry.FullName);
            if (!expected.TryGetValue(relative, out var manifestEntry) ||
                !found.Add(relative) || entry.Length != manifestEntry.Length)
                throw new InvalidDataException("The game package does not match its server manifest.");

            var unixFileType = (entry.ExternalAttributes >> 16) & 0xF000;
            if (unixFileType == 0xA000)
                throw new InvalidDataException("Symbolic links are not allowed in game packages.");

            expanded = checked(expanded + entry.Length);
            if (expanded > MaximumExpandedBytes || found.Count > MaximumFileCount)
                throw new InvalidDataException("The game package exceeds the local extraction limits.");

            var destination = CombineSafe(stagingDirectory, relative);
            Directory.CreateDirectory(Path.GetDirectoryName(destination)!);

            await using var source = entry.Open();
            await using var output = new FileStream(
                destination, FileMode.CreateNew, FileAccess.Write, FileShare.None,
                128 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
            using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            var buffer = new byte[128 * 1024];
            long written = 0;

            while (true)
            {
                var read = await source.ReadAsync(buffer, cancellationToken);
                if (read == 0)
                    break;

                written = checked(written + read);
                if (written > manifestEntry.Length || written > MaximumExpandedBytes)
                    throw new InvalidDataException("A package file expanded beyond its manifest size.");

                hash.AppendData(buffer, 0, read);
                await output.WriteAsync(buffer.AsMemory(0, read), cancellationToken);
            }

            if (written != manifestEntry.Length ||
                !string.Equals(
                    Convert.ToHexString(hash.GetHashAndReset()),
                    manifestEntry.Sha256,
                    StringComparison.OrdinalIgnoreCase))
                throw new InvalidDataException($"Integrity verification failed for '{relative}'.");
        }

        if (found.Count != expected.Count)
            throw new InvalidDataException("The game package is missing one or more files from its manifest.");
    }

    private static void ApplyVerifiedFiles(
        string installRoot,
        string stagingDirectory,
        string backupDirectory,
        string localRoot,
        Guid deviceId,
        AgentGameDeployment deployment,
        CancellationToken cancellationToken)
    {
        var manifestDirectory = Path.Combine(
            localRoot, "installed-manifests", deviceId.ToString("N"));
        Directory.CreateDirectory(manifestDirectory);
        var installedManifestPath = Path.Combine(manifestDirectory, $"{deployment.GameId:N}.json");

        var previousFiles = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        if (File.Exists(installedManifestPath))
        {
            var previous = JsonSerializer.Deserialize<List<AgentGameFileManifestEntry>>(
                File.ReadAllText(installedManifestPath), JsonOptions);
            if (previous is null)
                throw new InvalidDataException("The previous installed game manifest is invalid.");

            foreach (var file in previous)
                previousFiles.Add(NormalizeRelativePath(file.RelativePath));
        }

        var currentFiles = deployment.Files
            .Select(x => NormalizeRelativePath(x.RelativePath))
            .ToHashSet(StringComparer.OrdinalIgnoreCase);

        var changes = new List<RollbackEntry>();
        Directory.CreateDirectory(backupDirectory);

        try
        {
            foreach (var file in deployment.Files)
            {
                cancellationToken.ThrowIfCancellationRequested();
                var relative = NormalizeRelativePath(file.RelativePath);
                var source = CombineSafe(stagingDirectory, relative);
                var destination = CombineSafe(installRoot, relative);
                EnsureNoReparsePointPath(installRoot, Path.GetDirectoryName(destination)!);
                Directory.CreateDirectory(Path.GetDirectoryName(destination)!);

                BackupBeforeChange(destination, backupDirectory, relative, changes);
                var temporary = destination + $".gamedesk-{Guid.NewGuid():N}.tmp";
                try
                {
                    File.Copy(source, temporary, overwrite: false);
                    File.Move(temporary, destination, overwrite: true);
                }
                finally
                {
                    TryDeleteFile(temporary);
                }
            }

            foreach (var obsolete in previousFiles.Except(currentFiles, StringComparer.OrdinalIgnoreCase))
            {
                cancellationToken.ThrowIfCancellationRequested();
                var destination = CombineSafe(installRoot, obsolete);
                EnsureNoReparsePointPath(installRoot, Path.GetDirectoryName(destination)!);
                if (!File.Exists(destination))
                    continue;

                BackupBeforeChange(destination, backupDirectory, obsolete, changes);
                File.Delete(destination);
            }

            var manifestTemporary = installedManifestPath + $".{Guid.NewGuid():N}.tmp";
            try
            {
                File.WriteAllText(
                    manifestTemporary,
                    JsonSerializer.Serialize(deployment.Files, JsonOptions));
                BackupBeforeChange(installedManifestPath, backupDirectory, "__gamedesk_metadata__/installed-manifest.json", changes);
                File.Move(manifestTemporary, installedManifestPath, overwrite: true);
            }
            finally
            {
                TryDeleteFile(manifestTemporary);
            }

            // Disposable standard customer accounts must be able to execute and
            // read the managed game, but must never be able to modify its binaries.
            EnsureStandardUsersReadExecute(installRoot);
        }
        catch (Exception applyException)
        {
            if (!Rollback(changes))
                throw new GameDeploymentRollbackException(
                    $"Game update rollback was incomplete. Recovery files remain at: {backupDirectory}",
                    applyException);

            throw;
        }
    }

    private static void EnsureStandardUsersReadExecute(string installRoot)
    {
        if (!OperatingSystem.IsWindows())
            throw new PlatformNotSupportedException("Customer game permissions are managed by Windows ACLs.");

        var icacls = Path.Combine(Environment.SystemDirectory, "icacls.exe");
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = icacls,
            UseShellExecute = false,
            CreateNoWindow = true,
            ArgumentList =
            {
                installRoot,
                "/grant",
                "*S-1-5-32-545:(OI)(CI)(RX)",
                "/T"
            }
        }) ?? throw new IOException("Windows could not start icacls to grant customer read/execute access to the managed game.");

        if (!process.WaitForExit(120_000))
        {
            process.Kill(entireProcessTree: true);
            throw new IOException("Windows timed out while granting customer read/execute access to the managed game.");
        }

        if (process.ExitCode != 0)
            throw new IOException($"Windows could not grant the standard Users group read/execute access to the managed game (icacls exit {process.ExitCode}).");
    }

    private static void BackupBeforeChange(
        string destination,
        string backupDirectory,
        string relativePath,
        ICollection<RollbackEntry> changes)
    {
        if (File.Exists(destination))
        {
            var attributes = File.GetAttributes(destination);
            if ((attributes & FileAttributes.ReparsePoint) != 0)
                throw new IOException("A managed game file is a symbolic link or reparse point.");

            var backup = CombineSafe(backupDirectory, relativePath);
            Directory.CreateDirectory(Path.GetDirectoryName(backup)!);
            File.Copy(destination, backup, overwrite: true);
            changes.Add(new RollbackEntry(destination, backup, ExistedBefore: true));
        }
        else
        {
            changes.Add(new RollbackEntry(destination, null, ExistedBefore: false));
        }
    }

    private static bool Rollback(IEnumerable<RollbackEntry> changes)
    {
        var completed = true;
        foreach (var change in changes.Reverse())
        {
            try
            {
                if (change.ExistedBefore && change.BackupPath is not null && File.Exists(change.BackupPath))
                {
                    Directory.CreateDirectory(Path.GetDirectoryName(change.DestinationPath)!);
                    File.Copy(change.BackupPath, change.DestinationPath, overwrite: true);
                }
                else if (File.Exists(change.DestinationPath))
                {
                    File.Delete(change.DestinationPath);
                }
            }
            catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
            {
                // Continue restoring other files, but preserve all recovery files for manual repair.
                completed = false;
            }
        }

        return completed;
    }

    private static string ValidateInstallRoot(string value, string executablePath)
    {
        if (string.IsNullOrWhiteSpace(value) || !Path.IsPathFullyQualified(value))
            throw new InvalidDataException("The configured game install directory is invalid.");

        var root = Path.GetFullPath(value);
        if (root.StartsWith(@"\\", StringComparison.Ordinal) || !Directory.Exists(root))
            throw new InvalidDataException("The configured game install directory must be an existing local directory.");

        if (string.IsNullOrWhiteSpace(executablePath) || !Path.IsPathFullyQualified(executablePath))
            throw new InvalidDataException("The configured game executable path is invalid.");

        var executable = Path.GetFullPath(executablePath);
        if (!executable.StartsWith(root.TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar,
                StringComparison.OrdinalIgnoreCase) &&
            !string.Equals(executable, root, StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException("The game executable must be inside its configured install directory.");

        EnsureNoReparsePointPath(root, root);
        return root;
    }

    private static void EnsureNoReparsePointPath(string root, string directory)
    {
        var rootFull = Path.GetFullPath(root);
        var current = rootFull;
        if ((File.GetAttributes(current) & FileAttributes.ReparsePoint) != 0)
            throw new IOException("The game install directory cannot be a symbolic link or junction.");

        var relative = Path.GetRelativePath(rootFull, Path.GetFullPath(directory));
        if (relative == ".")
            return;

        foreach (var part in relative.Split(
                     [Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar],
                     StringSplitOptions.RemoveEmptyEntries))
        {
            current = Path.Combine(current, part);
            if (Directory.Exists(current) &&
                (File.GetAttributes(current) & FileAttributes.ReparsePoint) != 0)
                throw new IOException("A game install directory contains a symbolic link or junction.");
        }
    }

    private static string NormalizeRelativePath(string value)
    {
        if (string.IsNullOrWhiteSpace(value))
            throw new InvalidDataException("A package file path is empty.");

        var normalized = value.Replace('\\', '/');
        if (normalized.Length > 240 || normalized.StartsWith("/", StringComparison.Ordinal) ||
            normalized.Contains(':') || normalized.Any(char.IsControl))
            throw new InvalidDataException("A package file path is unsafe.");

        var parts = normalized.Split('/');
        if (parts[0].Equals("__gamedesk_metadata__", StringComparison.OrdinalIgnoreCase) ||
            parts.Any(part => part.Length == 0 || part is "." or ".." ||
                              part.EndsWith(".", StringComparison.Ordinal) ||
                              part.EndsWith(" ", StringComparison.Ordinal) ||
                              part.Any(c => "<>|?*\"".Contains(c))))
            throw new InvalidDataException("A package file path is unsafe.");

        return string.Join('/', parts);
    }

    private static string CombineSafe(string root, string relativePath)
    {
        var rootFull = Path.GetFullPath(root);
        var path = Path.GetFullPath(Path.Combine(
            rootFull, relativePath.Replace('/', Path.DirectorySeparatorChar)));
        var prefix = rootFull.TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar;
        if (!path.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException("A package path escaped its destination directory.");
        return path;
    }

    private static string GetLocalDeploymentRoot()
    {
        var localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        if (string.IsNullOrWhiteSpace(localAppData))
            throw new InvalidOperationException("The Windows user profile does not expose LocalAppData.");
        return Path.Combine(localAppData, "GameDesk", "Cyber", "Deployments");
    }

    private static async Task<string> HashFileAsync(string path, CancellationToken cancellationToken)
    {
        await using var stream = new FileStream(
            path, FileMode.Open, FileAccess.Read, FileShare.Read,
            128 * 1024, FileOptions.Asynchronous | FileOptions.SequentialScan);
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        var buffer = new byte[128 * 1024];
        while (true)
        {
            var read = await stream.ReadAsync(buffer, cancellationToken);
            if (read == 0)
                break;
            hash.AppendData(buffer, 0, read);
        }
        return Convert.ToHexString(hash.GetHashAndReset());
    }

    private static void TryDeleteFile(string path)
    {
        try
        {
            if (File.Exists(path))
                File.Delete(path);
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
        }
    }

    private static void TryDeleteDirectory(string path)
    {
        try
        {
            if (Directory.Exists(path))
                Directory.Delete(path, recursive: true);
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
        }
    }

    private sealed record RollbackEntry(
        string DestinationPath,
        string? BackupPath,
        bool ExistedBefore);
}
