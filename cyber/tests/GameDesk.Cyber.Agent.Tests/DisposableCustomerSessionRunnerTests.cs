using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Security.Principal;
using Microsoft.Win32;
using Microsoft.Extensions.Logging.Abstractions;
using GameDesk.Cyber.Agent.Services;
using Xunit;

namespace GameDesk.Cyber.Agent.Tests;

public sealed class DisposableCustomerSessionRunnerTests
{
    [Fact]
    public async Task UnjournaledReservedTemporaryAccountBlocksRecoveryAndIsNeverDeleted()
    {
        Assert.True(OperatingSystem.IsWindows(), "The local account recovery guard requires Windows.");
        var account = CreateLocalTestUser("Temporary GameDesk Cyber customer session account");
        var journalRoot = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),
            "GameDeskCyberUnjournaledAccountTests",
            Guid.NewGuid().ToString("N"));
        var journal = new CustomerProfileJournal(journalRoot);
        var runner = new DisposableCustomerSessionRunner(
            NullLogger<DisposableCustomerSessionRunner>.Instance,
            journal);

        try
        {
            Assert.True(runner.HasPendingCustomerProfileRecovery);
            await Assert.ThrowsAsync<InvalidDataException>(
                () => runner.RecoverAbandonedCustomerProfilesAsync());
            Assert.True(AccountExists(account.Name),
                "An unjournaled reserved account must be retained for manual recovery.");
            Assert.Empty(journal.ReadAll());
        }
        finally
        {
            // Dispose may retry recovery; this test intentionally leaves an unjournaled
            // account in place to verify the guard, so retain the account until assertions
            // are complete and then remove this exact test-owned account explicitly.
            try { await runner.DisposeAsync(); }
            catch (InvalidDataException) { }
            Array.Clear(account.Password);
            if (AccountExists(account.Name))
                NetUserDel(null, account.Name);
            try
            {
                if (Directory.Exists(journalRoot))
                    Directory.Delete(journalRoot, recursive: true);
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }

    [Fact]
    public void CustomerProfileJournalPersistsLifecycleUpdatesAndRejectsCorruptContent()
    {
        Assert.True(OperatingSystem.IsWindows(), "The protected journal requires Windows ACLs.");
        var root = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),
            "GameDeskCyberJournalTests",
            Guid.NewGuid().ToString("N"));
        try
        {
            var journal = new CustomerProfileJournal(root);
            var deviceId = Guid.NewGuid();
            var sessionId = Guid.NewGuid();
            var entry = new CustomerProfileJournalEntry(
                deviceId,
                sessionId,
                "GDC_0123456789ab",
                "S-1-5-21-100-200-300-1001",
                "S-1-5-5-0-12345",
                1,
                @"C:\Users\GDC_0123456789ab",
                "Provisioning",
                DateTimeOffset.UtcNow);

            journal.Upsert(entry);
            var reloaded = new CustomerProfileJournal(root);
            var persisted = Assert.Single(reloaded.ReadAll());
            Assert.Equal(deviceId, persisted.DeviceId);
            Assert.Equal(sessionId, persisted.SessionId);
            Assert.Equal("Provisioning", persisted.LifecycleState);

            reloaded.Upsert(persisted with { LifecycleState = "ProfileLoaded" });
            Assert.Equal("ProfileLoaded", Assert.Single(journal.ReadAll()).LifecycleState);

            journal.Remove(deviceId, sessionId);
            Assert.Empty(reloaded.ReadAll());

            journal.Upsert(entry);
            File.WriteAllText(Path.Combine(root, "customer-profiles.json"), "{ invalid json");
            Assert.Throws<InvalidDataException>(() => new CustomerProfileJournal(root).ReadAll());
        }
        finally
        {
            try
            {
                if (Directory.Exists(root))
                    Directory.Delete(root, recursive: true);
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }

    [Fact]
    public async Task RunsGameAsNonAdminInDisposableProfileAndDeletesItsDataAtSessionEnd()
    {
        Assert.True(OperatingSystem.IsWindows(), "This integration test requires Windows.");
        using var currentIdentity = WindowsIdentity.GetCurrent();
        var principal = new WindowsPrincipal(currentIdentity);
        var isLocalSystem = string.Equals(currentIdentity.User?.Value, "S-1-5-18", StringComparison.Ordinal);
        Assert.True(isLocalSystem || principal.IsInRole(WindowsBuiltInRole.Administrator),
            "The Windows integration runner must be LocalSystem or an elevated administrator.");

        var sessionId = Guid.NewGuid();
        var deviceId = Guid.NewGuid();
        var testRoot = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),
            "GameDeskCyberDisposableSessionTests",
            sessionId.ToString("N"));
        var gameInstall = Path.Combine(testRoot, "GameInstall");
        var markerPath = Path.Combine(gameInstall, "install-marker.txt");
        const string originalInstallMarker = "GameDesk managed game install must remain unchanged.";
        var journalRoot = Path.Combine(testRoot, "CustomerProfileJournal");
        var journal = new CustomerProfileJournal(journalRoot);
        var runner = new DisposableCustomerSessionRunner(
            NullLogger<DisposableCustomerSessionRunner>.Instance,
            journal);

        try
        {
            Directory.CreateDirectory(gameInstall);
            File.WriteAllText(markerPath, originalInstallMarker);
            ApplyAuthenticatedUserAccess(testRoot);
            ApplyReadOnlyGameInstallAccess(gameInstall);
            ApplyLocalSystemReadAccess(markerPath);

            var probeExecutable = Environment.GetEnvironmentVariable("GAMEDESK_CYBER_PROBE_EXE");
            Assert.False(string.IsNullOrWhiteSpace(probeExecutable),
                "The Windows GUI-subsystem disposable-session probe path must be provided by Cyber CI.");
            Assert.True(File.Exists(probeExecutable),
                $"The disposable-session GUI probe executable was not found: {probeExecutable}");

            var arguments = Quote(testRoot) + " " + Quote(gameInstall);

            var grant = new AgentGameLaunchGrant(
                GameId: Guid.NewGuid(),
                SessionId: sessionId,
                GameName: "Disposable profile integration probe",
                ExecutablePath: probeExecutable!,
                WorkingDirectory: gameInstall,
                Arguments: arguments,
                CustomerDataIsolationVerified: true);

            // The test process runs as LocalSystem in Session 0, while this
            // value targets the actual interactive desktop session hosted by CI.
            var targetSessionText = Environment.GetEnvironmentVariable("GAMEDESK_CYBER_TEST_SESSION_ID");
            var desktopSessionId = string.IsNullOrWhiteSpace(targetSessionText)
                ? checked((uint)Process.GetCurrentProcess().SessionId)
                : uint.Parse(targetSessionText, System.Globalization.CultureInfo.InvariantCulture);
            Assert.NotEqual(0u, desktopSessionId);
            await runner.StartGameAsync(grant, deviceId, desktopSessionId, CancellationToken.None);
            var activeJournalEntry = Assert.Single(journal.ReadAll());
            Assert.Equal(deviceId, activeJournalEntry.DeviceId);
            Assert.Equal(sessionId, activeJournalEntry.SessionId);
            Assert.False(string.IsNullOrWhiteSpace(activeJournalEntry.Sid));
            Assert.False(runner.HasPendingCustomerProfileRecovery);

            // A profile may still exist in memory after a failed partial teardown.
            // Its lifecycle state, not merely its matching IDs, must keep the pipe closed.
            journal.Upsert(activeJournalEntry with { LifecycleState = "CleanupPending" });
            Assert.True(runner.HasPendingCustomerProfileRecovery);

            try
            {
                await WaitForFileAsync(Path.Combine(testRoot, "complete.txt"), TimeSpan.FromSeconds(20));
            }
            catch (TimeoutException timeout)
            {
                var failurePath = Path.Combine(testRoot, "failure.txt");
                var startedPath = Path.Combine(testRoot, "started.txt");
                if (File.Exists(failurePath))
                    throw new InvalidOperationException(
                        "The disposable customer process reported an error: " + await File.ReadAllTextAsync(failurePath),
                        timeout);
                if (File.Exists(startedPath))
                    throw new InvalidOperationException(
                        "The disposable customer process started but did not complete its identity and profile probes. " +
                        $"Last exit code: {runner.LastGameExitCode?.ToString() ?? "still running"}.",
                        timeout);
                throw new InvalidOperationException(
                    "The disposable customer GUI process did not start its probe. " +
                    $"Last exit code: {runner.LastGameExitCode?.ToString() ?? "still running"}.",
                    timeout);
            }
            await WaitForGameExitAsync(runner, TimeSpan.FromSeconds(15));

            var accountName = (await File.ReadAllTextAsync(Path.Combine(testRoot, "account.txt"))).Trim();
            var accountSid = (await File.ReadAllTextAsync(Path.Combine(testRoot, "sid.txt"))).Trim();
            var profilePath = (await File.ReadAllTextAsync(Path.Combine(testRoot, "profile.txt"))).Trim();
            var wasAdmin = (await File.ReadAllTextAsync(Path.Combine(testRoot, "is-admin.txt"))).Trim();
            var actualDesktopSessionId = uint.Parse(
                (await File.ReadAllTextAsync(Path.Combine(testRoot, "session-id.txt"))).Trim(),
                System.Globalization.CultureInfo.InvariantCulture);
            var couldModifyGameInstall = (await File.ReadAllTextAsync(Path.Combine(testRoot, "can-modify-game-install.txt"))).Trim();

            Assert.False(string.IsNullOrWhiteSpace(accountName));
            Assert.Matches(@"^S-1-5-21-(\d+-){2}\d+-\d+$", accountSid);
            Assert.False(bool.Parse(wasAdmin), "The disposable customer token must not be a local administrator.");
            Assert.Equal(desktopSessionId, actualDesktopSessionId);
            Assert.False(bool.Parse(couldModifyGameInstall), "The disposable customer account must not be able to modify the installed game.");
            Assert.True(File.Exists(Path.Combine(profilePath, "NTUSER.DAT")),
                "Windows must create a real user profile registry hive.");
            Assert.True(File.Exists(Path.Combine(profilePath, "AppData", "Roaming", "GameDeskProbe", "customer.marker")));
            Assert.True(File.Exists(Path.Combine(profilePath, "AppData", "Local", "GameDeskProbe", "customer.marker")));
            Assert.True(File.Exists(Path.Combine(profilePath, "AppData", "Local", "Temp", "GameDeskProbe", "customer.marker")));
            Assert.True(File.Exists(Path.Combine(profilePath, "AppData", "Local", "GameDesk", "SessionData", "customer.marker")));
            using (var loadedHiveMarker = Registry.Users.OpenSubKey(
                       accountSid + @"\Software\GameDeskCyberDisposableSessionProbe", writable: false))
                Assert.NotNull(loadedHiveMarker);

            await runner.EndCurrentSessionAsync();

            Assert.False(Directory.Exists(profilePath), "The full disposable Windows profile must be removed.");
            using (var unloadedHive = Registry.Users.OpenSubKey(accountSid, writable: false))
                Assert.Null(unloadedHive);
            Assert.False(AccountExists(accountName), "The temporary local Windows account must be deleted.");
            Assert.Equal(originalInstallMarker, await File.ReadAllTextAsync(markerPath));
            Assert.False(runner.HasCustomerProfile);
            Assert.False(runner.IsGameRunning);
            Assert.Empty(journal.ReadAll());
        }
        finally
        {
            try { await runner.EndCurrentSessionAsync(); }
            catch { /* Preserve the original assertion or native failure. */ }
            await runner.DisposeAsync();
            try
            {
                if (Directory.Exists(testRoot))
                    Directory.Delete(testRoot, recursive: true);
            }
            catch (IOException)
            {
                // A remaining test directory is preferable to masking the real cleanup failure.
            }
            catch (UnauthorizedAccessException)
            {
            }
        }
    }

    [Fact]
    public async Task UnreviewedGameIsRejectedBeforeAnyExecutablePathIsOpened()
    {
        Assert.True(OperatingSystem.IsWindows(), "The disposable-session launch guard requires Windows.");

        var runner = new DisposableCustomerSessionRunner(
            NullLogger<DisposableCustomerSessionRunner>.Instance,
            new CustomerProfileJournal(Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),
                "GameDeskCyberUnreviewedLaunchTests",
                Guid.NewGuid().ToString("N"))));

        try
        {
            var grant = new AgentGameLaunchGrant(
                GameId: Guid.NewGuid(),
                SessionId: Guid.NewGuid(),
                GameName: "Unreviewed game",
                ExecutablePath: string.Empty,
                WorkingDirectory: string.Empty,
                Arguments: string.Empty,
                CustomerDataIsolationVerified: false);

            var exception = await Assert.ThrowsAsync<InvalidOperationException>(() =>
                runner.StartGameAsync(grant, Guid.NewGuid(), 1, CancellationToken.None));

            Assert.Contains("privacy review", exception.Message, StringComparison.OrdinalIgnoreCase);
            Assert.False(runner.HasCustomerProfile);
            Assert.False(runner.IsGameRunning);
        }
        finally
        {
            await runner.DisposeAsync();
        }
    }

    [Fact]
    public async Task RecoveryLeavesLoadedProfilesAloneThenDeletesOnlyMarkedOrphans()
    {
        Assert.True(OperatingSystem.IsWindows(), "This recovery test requires Windows.");
        using var currentIdentity = WindowsIdentity.GetCurrent();
        var principal = new WindowsPrincipal(currentIdentity);
        var isLocalSystem = string.Equals(currentIdentity.User?.Value, "S-1-5-18", StringComparison.Ordinal);
        Assert.True(isLocalSystem || principal.IsInRole(WindowsBuiltInRole.Administrator),
            "The Windows recovery test must run as LocalSystem or an elevated administrator.");

        const string gameDeskComment = "Temporary GameDesk Cyber customer session account";
        var markedAccount = CreateLocalTestUser(gameDeskComment);
        var unrelatedAccount = CreateLocalTestUser("Not a GameDesk account", "GDC_");
        var recoveryRoot = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),
            "GameDeskCyberDisposableSessionRecoveryTests",
            Guid.NewGuid().ToString("N"));
        var journal = new CustomerProfileJournal(Path.Combine(recoveryRoot, "CustomerProfileJournal"));
        var runner = new DisposableCustomerSessionRunner(
            NullLogger<DisposableCustomerSessionRunner>.Instance,
            journal);
        LoadedTestProfile? loadedProfile = null;
        string? markedAccountSid = null;
        string? markedProfilePath = null;

        try
        {
            loadedProfile = LoadTestProfile(markedAccount);
            markedProfilePath = loadedProfile.ProfilePath;
            Array.Clear(markedAccount.Password);
            markedAccountSid = GetAccountSidForTest(markedAccount.Name);

            using (var registration = Registry.LocalMachine.OpenSubKey(
                       @"SOFTWARE\Microsoft\Windows NT\CurrentVersion\ProfileList\" + markedAccountSid))
                Assert.NotNull(registration);

            // Simulate an upgrade from a version that created marked GDC_ accounts
            // but did not write a customer-profile journal.
            var liveRecoveryCount = await runner.RecoverAbandonedCustomerProfilesAsync();
            Assert.Equal(0, liveRecoveryCount);
            Assert.True(Directory.Exists(loadedProfile.ProfilePath));
            Assert.True(AccountExists(markedAccount.Name));
            var migrated = Assert.Single(journal.ReadAll().Where(entry => string.Equals(entry.AccountName, markedAccount.Name, StringComparison.OrdinalIgnoreCase)));
            Assert.Equal(markedAccount.Name, migrated.AccountName);
            Assert.Equal(markedAccountSid, migrated.Sid);
            Assert.Equal("RecoveryPending", migrated.LifecycleState);
            Assert.DoesNotContain(journal.ReadAll(), entry => string.Equals(entry.AccountName, unrelatedAccount.Name, StringComparison.OrdinalIgnoreCase));

            // Once the profile is safely unloaded, the same marked orphan is eligible.
            var abandonedProfilePath = loadedProfile.ProfilePath;
            loadedProfile.Unload();
            loadedProfile = null;

            var recovered = await runner.RecoverAbandonedCustomerProfilesAsync();
            Assert.Equal(1, recovered);
            Assert.False(Directory.Exists(abandonedProfilePath),
                "Recovery must remove the exact unloaded GameDesk customer profile.");
            using (var registration = Registry.LocalMachine.OpenSubKey(
                       @"SOFTWARE\Microsoft\Windows NT\CurrentVersion\ProfileList\" + markedAccountSid))
                Assert.Null(registration);
            Assert.False(AccountExists(markedAccount.Name),
                "The marked orphaned GameDesk account must be removed.");
            Assert.True(AccountExists(unrelatedAccount.Name),
                "Recovery must not remove a GDC_-prefixed account without the exact GameDesk ownership marker.");
            Assert.Empty(journal.ReadAll());
        }
        finally
        {
            try { loadedProfile?.Dispose(); }
            catch { /* Preserve the original assertion or native failure. */ }
            await runner.DisposeAsync();
            Array.Clear(markedAccount.Password);
            Array.Clear(unrelatedAccount.Password);

            if (AccountExists(unrelatedAccount.Name))
                NetUserDel(null, unrelatedAccount.Name);

            if (AccountExists(markedAccount.Name) &&
                (markedProfilePath is null || !Directory.Exists(markedProfilePath)) &&
                (markedAccountSid is null || Registry.LocalMachine.OpenSubKey(
                    @"SOFTWARE\Microsoft\Windows NT\CurrentVersion\ProfileList\" + markedAccountSid) is null))
                NetUserDel(null, markedAccount.Name);

            try
            {
                if (Directory.Exists(recoveryRoot))
                    Directory.Delete(recoveryRoot, recursive: true);
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }

    private static TestLocalUser CreateLocalTestUser(string comment, string accountPrefix = "GDC_")
    {
        var userName = accountPrefix + Guid.NewGuid().ToString("N")[..12];
        var password = ("Aa1!" + Guid.NewGuid().ToString("N") + "Z").ToCharArray();
        var namePointer = Marshal.StringToHGlobalUni(userName);
        var commentPointer = Marshal.StringToHGlobalUni(comment);
        var passwordPointer = Marshal.AllocHGlobal(checked((password.Length + 1) * sizeof(char)));
        var buffer = Marshal.AllocHGlobal(Marshal.SizeOf<TestUserInfo1>());
        var created = false;

        try
        {
            Marshal.Copy(password, 0, passwordPointer, password.Length);
            Marshal.WriteInt16(passwordPointer, password.Length * sizeof(char), 0);

            var info = new TestUserInfo1
            {
                Name = namePointer,
                Password = passwordPointer,
                Privilege = 1,
                Comment = commentPointer,
                Flags = 0x0001 | 0x0200 | 0x10000
            };
            Marshal.StructureToPtr(info, buffer, false);
            var result = NetUserAdd(null, 1, buffer, out _);
            if (result != 0)
                throw new InvalidOperationException($"Could not create the isolated recovery-test account (NetUserAdd {result}).");

            created = true;
            return new TestLocalUser(userName, password);
        }
        finally
        {
            Marshal.ZeroFreeGlobalAllocUnicode(passwordPointer);
            if (!created)
                Array.Clear(password);
            Marshal.FreeHGlobal(namePointer);
            Marshal.FreeHGlobal(commentPointer);
            Marshal.FreeHGlobal(buffer);
            if (!created && AccountExists(userName))
                NetUserDel(null, userName);
        }
    }

    private static LoadedTestProfile LoadTestProfile(TestLocalUser account)
    {
        IntPtr token = IntPtr.Zero;
        IntPtr profileHandle = IntPtr.Zero;
        IntPtr userNamePointer = IntPtr.Zero;
        var passwordPointer = Marshal.AllocHGlobal(checked((account.Password.Length + 1) * sizeof(char)));

        try
        {
            Marshal.Copy(account.Password, 0, passwordPointer, account.Password.Length);
            Marshal.WriteInt16(passwordPointer, account.Password.Length * sizeof(char), 0);

            if (!LogonUser(account.Name, Environment.MachineName, passwordPointer, 2, 0, out token))
                throw new System.ComponentModel.Win32Exception(
                    Marshal.GetLastWin32Error(), "Could not create the isolated test user's logon token.");

            userNamePointer = Marshal.StringToHGlobalUni(account.Name);
            var profileInfo = new TestProfileInfo
            {
                Size = (uint)Marshal.SizeOf<TestProfileInfo>(),
                Flags = 1,
                UserName = userNamePointer
            };
            if (!LoadUserProfile(token, ref profileInfo))
                throw new System.ComponentModel.Win32Exception(
                    Marshal.GetLastWin32Error(), "Could not load the isolated test user's Windows profile.");
            profileHandle = profileInfo.ProfileHandle;
            if (profileHandle == IntPtr.Zero)
                throw new InvalidOperationException("Windows did not return the isolated test profile handle.");

            uint required = 0;
            GetUserProfileDirectory(token, null, ref required);
            if (required == 0)
                throw new System.ComponentModel.Win32Exception(
                    Marshal.GetLastWin32Error(), "Windows did not return the isolated test profile directory.");
            var profileDirectory = new System.Text.StringBuilder(checked((int)required));
            if (!GetUserProfileDirectory(token, profileDirectory, ref required))
                throw new System.ComponentModel.Win32Exception(
                    Marshal.GetLastWin32Error(), "Could not read the isolated test profile directory.");

            var result = new LoadedTestProfile(
                Path.GetFullPath(profileDirectory.ToString()), token, profileHandle);
            token = IntPtr.Zero;
            profileHandle = IntPtr.Zero;
            return result;
        }
        finally
        {
            Marshal.ZeroFreeGlobalAllocUnicode(passwordPointer);
            if (profileHandle != IntPtr.Zero && token != IntPtr.Zero)
                UnloadUserProfile(token, profileHandle);
            if (userNamePointer != IntPtr.Zero)
                Marshal.FreeHGlobal(userNamePointer);
            if (token != IntPtr.Zero)
                CloseHandle(token);
        }
    }

    private sealed class LoadedTestProfile(
        string profilePath,
        IntPtr token,
        IntPtr profileHandle) : IDisposable
    {
        private IntPtr tokenHandle = token;
        private IntPtr loadedProfileHandle = profileHandle;

        public string ProfilePath { get; } = profilePath;

        public void Unload()
        {
            if (loadedProfileHandle != IntPtr.Zero)
            {
                if (!UnloadUserProfile(tokenHandle, loadedProfileHandle))
                    throw new System.ComponentModel.Win32Exception(
                        Marshal.GetLastWin32Error(), "Could not unload the isolated test profile.");
                loadedProfileHandle = IntPtr.Zero;
            }

            if (tokenHandle != IntPtr.Zero)
            {
                CloseHandle(tokenHandle);
                tokenHandle = IntPtr.Zero;
            }
        }

        public void Dispose() => Unload();
    }

    private static string GetAccountSidForTest(string accountName)
    {
        var account = new NTAccount(Environment.MachineName, accountName);
        return ((SecurityIdentifier)account.Translate(typeof(SecurityIdentifier))).Value;
    }

    private sealed record TestLocalUser(string Name, char[] Password);

    [StructLayout(LayoutKind.Sequential)]
    private struct TestUserInfo1
    {
        public IntPtr Name;
        public IntPtr Password;
        public uint PasswordAge;
        public uint Privilege;
        public IntPtr HomeDirectory;
        public IntPtr Comment;
        public uint Flags;
        public IntPtr ScriptPath;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct TestProfileInfo
    {
        public uint Size;
        public uint Flags;
        public IntPtr UserName;
        public IntPtr ProfilePath;
        public IntPtr DefaultPath;
        public IntPtr ServerName;
        public IntPtr PolicyPath;
        public IntPtr ProfileHandle;
    }

    [DllImport("netapi32.dll", CharSet = CharSet.Unicode)]
    private static extern int NetUserAdd(
        string? serverName, uint level, IntPtr buffer, out uint parameterError);

    [DllImport("netapi32.dll", CharSet = CharSet.Unicode)]
    private static extern int NetUserDel(string? serverName, string userName);

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool LogonUser(
        string userName, string domain, IntPtr password, int logonType, int logonProvider, out IntPtr token);

    [DllImport("userenv.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool LoadUserProfile(IntPtr token, ref TestProfileInfo profileInfo);

    [DllImport("userenv.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool UnloadUserProfile(IntPtr token, IntPtr profileHandle);

    [DllImport("userenv.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetUserProfileDirectory(
        IntPtr token, System.Text.StringBuilder? profileDirectory, ref uint size);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseHandle(IntPtr handle);

    private static async Task WaitForFileAsync(string path, TimeSpan timeout)
    {
        var deadline = DateTimeOffset.UtcNow + timeout;
        while (DateTimeOffset.UtcNow < deadline)
        {
            if (File.Exists(path))
                return;
            await Task.Delay(100);
        }
        throw new TimeoutException($"The disposable customer process did not create '{Path.GetFileName(path)}'.");
    }

    private static async Task WaitForGameExitAsync(
        DisposableCustomerSessionRunner runner,
        TimeSpan timeout)
    {
        var deadline = DateTimeOffset.UtcNow + timeout;
        while (DateTimeOffset.UtcNow < deadline)
        {
            if (!runner.IsGameRunning)
                return;
            await Task.Delay(100);
        }
        throw new TimeoutException("The disposable customer game process did not exit.");
    }

    private static void ApplyAuthenticatedUserAccess(string directory)
    {
        var icacls = Path.Combine(Environment.SystemDirectory, "icacls.exe");
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = icacls,
            UseShellExecute = false,
            CreateNoWindow = true,
            ArgumentList = { directory, "/grant", "*S-1-5-11:(OI)(CI)M" }
        }) ?? throw new IOException("Could not start icacls for the isolated profile test directory.");

        if (!process.WaitForExit(10_000) || process.ExitCode != 0)
            throw new IOException("Could not grant the isolated test account access to its own test marker directory.");
    }

    private static void ApplyReadOnlyGameInstallAccess(string directory)
    {
        var icacls = Path.Combine(Environment.SystemDirectory, "icacls.exe");
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = icacls,
            UseShellExecute = false,
            CreateNoWindow = true,
            ArgumentList =
            {
                directory,
                "/inheritance:r",
                "/grant:r",
                "*S-1-5-18:(OI)(CI)F",
                "*S-1-5-32-544:(OI)(CI)F",
                "*S-1-5-32-545:(OI)(CI)(RX)",
                "/T"
            }
        }) ?? throw new IOException("Could not start icacls for the read-only game installation test.");

        if (!process.WaitForExit(10_000) || process.ExitCode != 0)
            throw new IOException("Could not apply a read/execute-only ACL to the isolated game installation test directory.");
    }

    private static void ApplyLocalSystemReadAccess(string path)
    {
        var icacls = Path.Combine(Environment.SystemDirectory, "icacls.exe");
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = icacls,
            UseShellExecute = false,
            CreateNoWindow = true,
            ArgumentList = { path, "/grant", "*S-1-5-18:(R)" }
        }) ?? throw new IOException("Could not start icacls to preserve LocalSystem read access to the game-install marker.");

        if (!process.WaitForExit(10_000) || process.ExitCode != 0)
            throw new IOException("Could not grant LocalSystem read access to the game-install marker.");
    }

    private static bool AccountExists(string accountName)
    {
        try
        {
            var account = new NTAccount(Environment.MachineName, accountName);
            _ = account.Translate(typeof(SecurityIdentifier));
            return true;
        }
        catch (IdentityNotMappedException)
        {
            return false;
        }
    }

    private static string Quote(string value) =>
        "\"" + value.Replace("\"", "\\\"", StringComparison.Ordinal) + "\"";
}
