using System.Security.AccessControl;
using System.Security.Principal;
using Microsoft.Extensions.Logging.Abstractions;
using GameDesk.Cyber.Agent.Services;
using Xunit;

namespace GameDesk.Cyber.Agent.Tests;

public sealed class SessionWorkspaceCleanerTests
{
    [Fact]
    public async Task ClearAsync_RemovesWorkspaceContentsWithoutFollowingDirectoryJunctions()
    {
        Assert.True(OperatingSystem.IsWindows(), "The session workspace ACL and junction cleanup test requires Windows.");

        var deviceId = Guid.NewGuid();
        var workspace = SessionWorkspaceCleaner.GetWorkspaceDirectory(deviceId);
        var outsideRoot = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),
            "GameDeskCyberSessionCleanerTests",
            Guid.NewGuid().ToString("N"));
        var outsideMarker = Path.Combine(outsideRoot, "shop-data-must-survive.txt");
        var cleaner = new SessionWorkspaceCleaner(
            NullLogger<SessionWorkspaceCleaner>.Instance);

        try
        {
            Directory.CreateDirectory(outsideRoot);
            await File.WriteAllTextAsync(outsideMarker, "This file is outside the GameDesk session workspace.");

            // Simulate a workspace created by an older Agent version, which
            // granted Modify to every authenticated local user. Provisioning must
            // remove that legacy grant before the workspace is reused.
            Directory.CreateDirectory(workspace);
            GrantAuthenticatedUserModify(workspace);
            cleaner.EnsureWorkspace(deviceId);
            AssertNoAuthenticatedUserAllowRules(workspace);
            AssertNoAuthenticatedUserAllowRules(Path.GetDirectoryName(workspace)!);

            var sessionMarker = Path.Combine(workspace, "customer-session-marker.txt");
            await File.WriteAllTextAsync(sessionMarker, "temporary customer data");

            // A game may create a junction while it owns the per-device workspace.
            // Cleanup must remove the link itself, never recurse into its target.
            var junction = Path.Combine(workspace, "external-shop-data");
            Directory.CreateSymbolicLink(junction, outsideRoot);

            await cleaner.ClearAsync(deviceId, CancellationToken.None);

            Assert.True(File.Exists(outsideMarker),
                "Clearing a customer workspace must never delete data reached through a junction.");
            Assert.Equal(
                "This file is outside the GameDesk session workspace.",
                await File.ReadAllTextAsync(outsideMarker));
            Assert.True(Directory.Exists(workspace),
                "The locked, empty per-device workspace should be recreated after cleanup.");
            Assert.Empty(Directory.EnumerateFileSystemEntries(workspace));
            Assert.False(File.Exists(sessionMarker),
                "Customer data stored directly in the GameDesk workspace must be deleted.");
            Assert.False(Directory.Exists(junction),
                "The junction itself must be removed from the customer workspace.");
        }
        finally
        {
            // Only remove test-owned paths. Never recursively traverse a workspace
            // entry that might have been replaced by a reparse point during a failure.
            try
            {
                if (Directory.Exists(workspace))
                {
                    foreach (var entry in Directory.EnumerateFileSystemEntries(workspace))
                    {
                        var attributes = File.GetAttributes(entry);
                        if ((attributes & FileAttributes.ReparsePoint) != 0)
                        {
                            if ((attributes & FileAttributes.Directory) != 0)
                                Directory.Delete(entry, recursive: false);
                            else
                                File.Delete(entry);
                        }
                        else if ((attributes & FileAttributes.Directory) != 0)
                        {
                            Directory.Delete(entry, recursive: true);
                        }
                        else
                        {
                            File.Delete(entry);
                        }
                    }
                    Directory.Delete(workspace, recursive: false);
                }
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }

            try
            {
                if (Directory.Exists(outsideRoot))
                    Directory.Delete(outsideRoot, recursive: true);
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }

    private static void GrantAuthenticatedUserModify(string directory)
    {
        var icaclsPath = Path.Combine(Environment.SystemDirectory, "icacls.exe");
        using var process = System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo
        {
            FileName = icaclsPath,
            UseShellExecute = false,
            CreateNoWindow = true,
            ArgumentList = { directory, "/grant", "*S-1-5-11:(OI)(CI)M" }
        }) ?? throw new IOException("Windows could not start icacls to seed the legacy workspace ACL test.");

        if (!process.WaitForExit(10_000))
        {
            process.Kill(entireProcessTree: true);
            throw new IOException("Windows timed out while seeding the legacy workspace ACL test.");
        }

        if (process.ExitCode != 0)
            throw new IOException("Windows could not seed the legacy authenticated-user workspace grant.");
    }

    private static void AssertNoAuthenticatedUserAllowRules(string directory)
    {
        var security = new DirectoryInfo(directory).GetAccessControl(AccessControlSections.Access);
        var rules = security.GetAccessRules(
            includeExplicit: true,
            includeInherited: true,
            targetType: typeof(SecurityIdentifier));

        Assert.DoesNotContain(
            rules.Cast<FileSystemAccessRule>(),
            rule => rule.IdentityReference is SecurityIdentifier sid &&
                    sid.Value == "S-1-5-11" &&
                    rule.AccessControlType == AccessControlType.Allow);
    }

    [Fact]
    public async Task ClearAsync_RejectsAReparsePointUsedAsTheWorkspaceRoot()
    {
        Assert.True(OperatingSystem.IsWindows(), "The session workspace reparse-point test requires Windows.");

        var deviceId = Guid.NewGuid();
        var workspace = SessionWorkspaceCleaner.GetWorkspaceDirectory(deviceId);
        var outsideRoot = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),
            "GameDeskCyberSessionCleanerTests",
            Guid.NewGuid().ToString("N"));
        var outsideMarker = Path.Combine(outsideRoot, "must-survive.txt");
        var cleaner = new SessionWorkspaceCleaner(
            NullLogger<SessionWorkspaceCleaner>.Instance);

        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(workspace)!);
            Directory.CreateDirectory(outsideRoot);
            await File.WriteAllTextAsync(outsideMarker, "outside");
            Directory.CreateSymbolicLink(workspace, outsideRoot);

            await Assert.ThrowsAsync<IOException>(
                () => cleaner.ClearAsync(deviceId, CancellationToken.None));

            Assert.True(File.Exists(outsideMarker),
                "A workspace root that is a junction must be rejected without touching its target.");
            Assert.True(Directory.Exists(workspace));
            Assert.True((File.GetAttributes(workspace) & FileAttributes.ReparsePoint) != 0);
        }
        finally
        {
            try
            {
                if (Directory.Exists(workspace) &&
                    (File.GetAttributes(workspace) & FileAttributes.ReparsePoint) != 0)
                    Directory.Delete(workspace, recursive: false);
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }

            try
            {
                if (Directory.Exists(outsideRoot))
                    Directory.Delete(outsideRoot, recursive: true);
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }
}
