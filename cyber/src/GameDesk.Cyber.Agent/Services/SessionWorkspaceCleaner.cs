using System.IO;
using System.Diagnostics;

namespace GameDesk.Cyber.Agent.Services;

/// <summary>
/// Clears only the dedicated GameDesk session workspace. It deliberately does not
/// recurse through a Windows user profile, browser profile, or game installation.
/// </summary>
public sealed class SessionWorkspaceCleaner(ILogger<SessionWorkspaceCleaner> logger)
{
    private static readonly object AccessLock = new();
    private static readonly HashSet<string> PreparedSharedRoots = new(StringComparer.OrdinalIgnoreCase);
    private static readonly HashSet<string> RestrictedDirectories = new(StringComparer.OrdinalIgnoreCase);
    public static string GetWorkspaceDirectory(Guid deviceId)
    {
        if (deviceId == Guid.Empty)
            throw new ArgumentException("A device ID is required.", nameof(deviceId));

        var commonData = Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData);
        if (string.IsNullOrWhiteSpace(commonData))
            throw new InvalidOperationException("Windows does not expose the common application data directory.");

        // ProgramData is stable across the Session 0 Agent and interactive desktop.
        // This dedicated subtree is intentionally service-owned, not user-writable.
        return Path.GetFullPath(Path.Combine(
            commonData, "GameDeskCyberSessions", deviceId.ToString("N")));
    }

    public void EnsureWorkspace(Guid deviceId)
    {
        if (!OperatingSystem.IsWindows())
            throw new PlatformNotSupportedException("Session workspace ACL provisioning requires Windows.");

        var path = GetWorkspaceDirectory(deviceId);
        var sharedRoot = Path.GetDirectoryName(path)!;
        EnsureSharedRoot(sharedRoot);
        Directory.CreateDirectory(path);

        var attributes = File.GetAttributes(path);
        if ((attributes & FileAttributes.ReparsePoint) != 0)
            throw new IOException("The session workspace root cannot be a symbolic link or junction.");

        // The customer game writes to its disposable Windows profile. The
        // ProgramData workspace is Agent-owned recovery/cleanup storage and must
        // not be writable by every local authenticated user.
        lock (AccessLock)
        {
            if (!RestrictedDirectories.Contains(path))
            {
                EnsureRestrictedDirectoryAccess(path);
                RestrictedDirectories.Add(path);
            }
        }
    }

    private static void EnsureSharedRoot(string sharedRoot)
    {
        lock (AccessLock)
        {
            if (PreparedSharedRoots.Contains(sharedRoot))
                return;

            Directory.CreateDirectory(sharedRoot);
            if ((File.GetAttributes(sharedRoot) & FileAttributes.ReparsePoint) != 0)
                throw new IOException("The shared session data root cannot be a symbolic link or junction.");

            // Reset the shared parent's inherited ACLs so only LocalSystem and local
            // Administrators can access the Agent-owned cleanup workspace. Customer
            // games use their disposable Windows profile for writable data instead.
            EnsureRestrictedSharedRootAccess(sharedRoot);
            PreparedSharedRoots.Add(sharedRoot);
        }
    }

    private static void EnsureRestrictedSharedRootAccess(string path)
    {
        var icaclsPath = Path.Combine(Environment.SystemDirectory, "icacls.exe");
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = icaclsPath,
            UseShellExecute = false,
            CreateNoWindow = true,
            ArgumentList =
            {
                path,
                "/inheritance:r",
                "/grant:r",
                "*S-1-5-18:(OI)(CI)F",
                "*S-1-5-32-544:(OI)(CI)F"
            }
        }) ?? throw new IOException("Windows could not start icacls to secure the session data root.");

        if (!process.WaitForExit(10_000))
        {
            process.Kill(entireProcessTree: true);
            throw new IOException("Windows timed out while securing the session data root.");
        }

        if (process.ExitCode != 0)
            throw new IOException("Windows could not apply the restricted session data root ACL.");

        RemoveAuthenticatedUserGrant(path);
    }

    private static void EnsureRestrictedDirectoryAccess(string path)
    {
        var icaclsPath = Path.Combine(Environment.SystemDirectory, "icacls.exe");
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = icaclsPath,
            UseShellExecute = false,
            CreateNoWindow = true,
            ArgumentList =
            {
                path,
                "/inheritance:r",
                "/grant:r",
                "*S-1-5-18:(OI)(CI)F",
                "*S-1-5-32-544:(OI)(CI)F"
            }
        }) ?? throw new IOException("Windows could not start icacls to restrict the session workspace.");

        if (!process.WaitForExit(10_000))
        {
            process.Kill(entireProcessTree: true);
            throw new IOException("Windows timed out while restricting session workspace permissions.");
        }

        if (process.ExitCode != 0)
            throw new IOException("Windows could not restrict the session workspace to Agent and administrator access.");

        RemoveAuthenticatedUserGrant(path);
    }

    private static void RemoveAuthenticatedUserGrant(string path)
    {
        var icaclsPath = Path.Combine(Environment.SystemDirectory, "icacls.exe");
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = icaclsPath,
            UseShellExecute = false,
            CreateNoWindow = true,
            ArgumentList = { path, "/remove:g", "*S-1-5-11" }
        }) ?? throw new IOException("Windows could not start icacls to remove legacy authenticated-user access.");

        if (!process.WaitForExit(10_000))
        {
            process.Kill(entireProcessTree: true);
            throw new IOException("Windows timed out while removing legacy authenticated-user workspace access.");
        }

        if (process.ExitCode != 0)
            throw new IOException("Windows could not remove legacy authenticated-user workspace access.");
    }

    public Task ClearAsync(Guid deviceId, CancellationToken cancellationToken)
    {
        var root = GetWorkspaceDirectory(deviceId);
        EnsureSharedRoot(Path.GetDirectoryName(root)!);
        Directory.CreateDirectory(root);

        var attributes = File.GetAttributes(root);
        if ((attributes & FileAttributes.ReparsePoint) != 0)
            throw new IOException("The session workspace root cannot be a symbolic link or junction.");

        // Revoke all interactive-user access before enumerating or deleting entries.
        // This prevents a customer process from racing cleanup by replacing a child
        // directory with a junction while the service is walking the workspace.
        lock (AccessLock)
        {
            EnsureRestrictedDirectoryAccess(root);
            RestrictedDirectories.Add(root);
        }

        foreach (var entry in Directory.EnumerateFileSystemEntries(root))
        {
            cancellationToken.ThrowIfCancellationRequested();
            DeleteEntryWithoutFollowingLinks(entry);
        }

        // Keep the empty directory with its restricted LocalSystem/Administrators ACL.
        logger.LogInformation(
            "Cleared and locked the Agent-owned session workspace for device {DeviceId}.",
            deviceId);
        return Task.CompletedTask;
    }

    private static void DeleteEntryWithoutFollowingLinks(string path)
    {
        var attributes = File.GetAttributes(path);
        var isDirectory = (attributes & FileAttributes.Directory) != 0;
        var isReparsePoint = (attributes & FileAttributes.ReparsePoint) != 0;

        if (isReparsePoint)
        {
            if (isDirectory)
                Directory.Delete(path, recursive: false);
            else
                File.Delete(path);
            return;
        }

        if (!isDirectory)
        {
            File.Delete(path);
            return;
        }

        foreach (var child in Directory.EnumerateFileSystemEntries(path))
            DeleteEntryWithoutFollowingLinks(child);

        Directory.Delete(path, recursive: false);
    }
}
