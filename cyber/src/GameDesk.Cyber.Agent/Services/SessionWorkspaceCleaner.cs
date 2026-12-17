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
    private static readonly HashSet<string> WritableDirectories = new(StringComparer.OrdinalIgnoreCase);
    public static string GetWorkspaceDirectory(Guid deviceId)
    {
        if (deviceId == Guid.Empty)
            throw new ArgumentException("A device ID is required.", nameof(deviceId));

        var commonData = Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData);
        if (string.IsNullOrWhiteSpace(commonData))
            throw new InvalidOperationException("Windows does not expose the common application data directory.");

        // ProgramData is shared between the Windows service account and the interactive
        // Launcher/game user, unlike LocalAppData which points at different profiles.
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

        lock (AccessLock)
        {
            if (WritableDirectories.Contains(path))
                return;

            EnsureDirectoryAccess(path, "M");
            WritableDirectories.Add(path);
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

            // Reset the shared parent's inherited ACLs: the service identity and local
            // Administrators retain full control; normal authenticated users can only
            // traverse/list it. Each device workspace receives temporary Modify access
            // only while that PC has an active customer session.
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
                "*S-1-5-32-544:(OI)(CI)F",
                "*S-1-5-11:(OI)(CI)RX"
            }
        }) ?? throw new IOException("Windows could not start icacls to secure the session data root.");

        if (!process.WaitForExit(10_000))
        {
            process.Kill(entireProcessTree: true);
            throw new IOException("Windows timed out while securing the session data root.");
        }

        if (process.ExitCode != 0)
            throw new IOException("Windows could not apply the restricted session data root ACL.");
    }

    private static void EnsureDirectoryAccess(string path, string rights)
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
                "/grant",
                $"*S-1-5-11:(OI)(CI){rights}"
            }
        }) ?? throw new IOException("Windows could not start icacls to provision the session workspace.");

        if (!process.WaitForExit(10_000))
        {
            process.Kill(entireProcessTree: true);
            throw new IOException("Windows timed out while provisioning session workspace permissions.");
        }

        if (process.ExitCode != 0)
            throw new IOException("Windows could not apply the required session workspace permissions.");
    }

    public Task ClearAsync(Guid deviceId, CancellationToken cancellationToken)
    {
        var root = GetWorkspaceDirectory(deviceId);
        EnsureSharedRoot(Path.GetDirectoryName(root)!);
        Directory.CreateDirectory(root);

        var attributes = File.GetAttributes(root);
        if ((attributes & FileAttributes.ReparsePoint) != 0)
            throw new IOException("The session workspace root cannot be a symbolic link or junction.");

        foreach (var entry in Directory.EnumerateFileSystemEntries(root))
        {
            cancellationToken.ThrowIfCancellationRequested();
            DeleteEntryWithoutFollowingLinks(entry);
        }

        // Recreate the empty directory so the temporary Modify ACL is removed.
        // It inherits only the shared parent's read/traverse permission while idle.
        Directory.Delete(root, recursive: false);
        Directory.CreateDirectory(root);

        lock (AccessLock)
            WritableDirectories.Remove(root);

        logger.LogInformation(
            "Cleared and locked the GameDesk-managed session workspace for device {DeviceId}.",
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
