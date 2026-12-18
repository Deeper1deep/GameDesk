using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using Microsoft.Win32;
using Microsoft.Win32.SafeHandles;

namespace GameDesk.Cyber.Agent.Services;

/// <summary>
/// Owns one disposable standard Windows account for the current paid customer
/// session. Every game process is started from that account's loaded profile
/// and inside a kill-on-close Job Object.
/// </summary>
public sealed class DisposableCustomerSessionRunner(
    ILogger<DisposableCustomerSessionRunner> logger,
    CustomerProfileJournal journal)
    : IAsyncDisposable
{
    private const uint UserPrivUser = 1;
    private const uint UserFlagScript = 0x0001;
    private const uint UserFlagNormalAccount = 0x0200;
    private const uint UserFlagPasswordNeverExpires = 0x10000;
    private const int Logon32LogonInteractive = 2;
    private const int Logon32ProviderDefault = 0;
    private const uint TokenAllAccess = 0x000F01FF;
    private const uint TokenQuery = 0x0008;
    private const int SecurityImpersonation = 2;
    private const int TokenPrimary = 1;
    private const int TokenImpersonation = 2;
    private const int TokenGroups = 2;
    private const int TokenSessionId = 12;
    private const uint SeGroupLogonId = 0xC0000000;
    private const uint CreateSuspended = 0x00000004;
    private const uint CreateUnicodeEnvironment = 0x00000400;
    private const uint CreateNoWindow = 0x08000000;
    private const uint InfiniteWait = 0xFFFFFFFF;
    private const uint JobObjectLimitKillOnJobClose = 0x00002000;
    private const int JobObjectExtendedLimitInformationClass = 9;
    private const uint ProfileNoUi = 1;
    private const uint Infinite = 0xFFFFFFFF;
    private const int NerrUserExists = 2224;
    private const int ErrorMemberInAlias = 1378;
    private const int ErrorMoreData = 234;
    private const uint UserFilterNormalAccount = 0x0002;
    private const string DisposableAccountComment = "Temporary GameDesk Cyber customer session account";
    private const string ProfileListRegistryPath = @"SOFTWARE\Microsoft\Windows NT\CurrentVersion\ProfileList";

    private readonly SemaphoreSlim gate = new(1, 1);
    private CustomerProfile? customerProfile;
    private ActiveGame? activeGame;
    private int? lastGameExitCode;

    public bool HasPendingCustomerProfileRecovery
    {
        get
        {
            gate.Wait();
            try
            {
                var entries = journal.ReadAll();
                return entries.Any(entry => customerProfile is null ||
                    entry.DeviceId != customerProfile.DeviceId || entry.SessionId != customerProfile.SessionId);
            }
            finally { gate.Release(); }
        }
    }

    public bool HasCustomerProfile
    {
        get
        {
            gate.Wait();
            try { return customerProfile is not null; }
            finally { gate.Release(); }
        }
    }

    public bool IsGameRunning
    {
        get
        {
            gate.Wait();
            try
            {
                if (activeGame is null)
                    return false;
                try { return !activeGame.Process.HasExited; }
                catch (InvalidOperationException) { return false; }
            }
            finally { gate.Release(); }
        }
    }

    /// <summary>
    /// Exit code of the most recently completed game process, useful for
    /// diagnostics when a game fails before the customer UI can be shown.
    /// </summary>
    public int? LastGameExitCode
    {
        get
        {
            gate.Wait();
            try { return lastGameExitCode; }
            finally { gate.Release(); }
        }
    }

    /// <summary>
    /// Recovers only disposable accounts recorded in the protected lifecycle journal.
    /// Unjournaled Windows accounts are never removed by this method.
    /// </summary>
    public async Task<int> RecoverAbandonedCustomerProfilesAsync(CancellationToken cancellationToken = default)
    {
        if (!OperatingSystem.IsWindows())
            return 0;

        await gate.WaitAsync(cancellationToken);
        try
        {
            if (customerProfile is not null || activeGame is not null)
                return 0;
            return RecoverAbandonedCustomerProfilesCore(cancellationToken);
        }
        finally
        {
            gate.Release();
        }
    }

    private int RecoverAbandonedCustomerProfilesCore(CancellationToken cancellationToken)
    {
        var profilesDirectory = GetProfilesDirectory();
        var markedAccounts = EnumerateDisposableCustomerAccounts()
            .ToDictionary(x => x.Name, x => x.Comment, StringComparer.OrdinalIgnoreCase);
        var entries = journal.ReadAll();
        var recovered = 0;

        foreach (var entry in entries)
        {
            cancellationToken.ThrowIfCancellationRequested();

            var resolvedSid = TryGetAccountSidByName(entry.AccountName);
            var accountExists = !string.IsNullOrWhiteSpace(resolvedSid);
            if (accountExists &&
                (!markedAccounts.TryGetValue(entry.AccountName, out var accountComment) ||
                 !string.Equals(accountComment, DisposableAccountComment, StringComparison.Ordinal)))
            {
                logger.LogWarning("Skipped journaled account {AccountName}: its live account marker did not match.", entry.AccountName);
                continue;
            }

            if (!accountExists && string.IsNullOrWhiteSpace(entry.Sid))
            {
                journal.Remove(entry.DeviceId, entry.SessionId);
                recovered++;
                continue;
            }

            var sid = accountExists ? resolvedSid : entry.Sid;
            if (string.IsNullOrWhiteSpace(sid) ||
                !Regex.IsMatch(sid, @"^S-1-5-21-(\d+-){2}\d+-\d+$", RegexOptions.CultureInvariant) ||
                (entry.Sid is not null && !string.Equals(entry.Sid, sid, StringComparison.Ordinal)))
            {
                logger.LogWarning("Skipped journaled account {AccountName}: its local SID could not be verified.", entry.AccountName);
                continue;
            }

            var hasRegisteredProfile = TryGetRegisteredProfilePath(sid, out var registeredProfilePath);
            var candidatePath = !string.IsNullOrWhiteSpace(entry.ProfilePath)
                ? entry.ProfilePath
                : hasRegisteredProfile
                    ? registeredProfilePath
                    : Path.Combine(profilesDirectory, entry.AccountName);
            if (string.IsNullOrWhiteSpace(candidatePath))
            {
                logger.LogWarning("Skipped journaled account {AccountName}: Windows did not provide an exact profile path.", entry.AccountName);
                continue;
            }

            var expectedProfilePath = Path.GetFullPath(candidatePath);
            if (!IsPathWithin(expectedProfilePath, profilesDirectory))
            {
                logger.LogWarning("Skipped journaled account {AccountName}: its profile path is outside the configured Windows profile directory.", entry.AccountName);
                continue;
            }

            if (hasRegisteredProfile)
            {
                if (string.IsNullOrWhiteSpace(registeredProfilePath) ||
                    !PathsEqual(registeredProfilePath, expectedProfilePath))
                {
                    logger.LogWarning("Skipped journaled account {AccountName}: its registered profile path did not match the journal.", entry.AccountName);
                    continue;
                }
            }
            else if (Directory.Exists(expectedProfilePath))
            {
                logger.LogWarning("Skipped journaled account {AccountName}: an unregistered profile directory still exists.", entry.AccountName);
                continue;
            }

            if (Directory.Exists(expectedProfilePath))
            {
                try
                {
                    if ((File.GetAttributes(expectedProfilePath) & FileAttributes.ReparsePoint) != 0)
                    {
                        logger.LogWarning("Skipped journaled account {AccountName}: the profile path is a reparse point.", entry.AccountName);
                        continue;
                    }
                }
                catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
                {
                    logger.LogWarning(exception, "Skipped journaled account {AccountName}: the profile path could not be inspected.", entry.AccountName);
                    continue;
                }
            }

            var pendingEntry = entry with
            {
                Sid = sid,
                ProfilePath = expectedProfilePath,
                LifecycleState = "RecoveryPending",
                UpdatedAtUtc = DateTimeOffset.UtcNow
            };
            journal.Upsert(pendingEntry);

            if (!TryDeleteProfileThroughCim(sid, expectedProfilePath, out var profileFailure))
            {
                logger.LogWarning("Skipped journaled account {AccountName}: profile cleanup was refused: {Reason}.", entry.AccountName, profileFailure);
                continue;
            }

            if (Directory.Exists(expectedProfilePath) || TryGetRegisteredProfilePath(sid, out _))
            {
                logger.LogWarning("Skipped journaled account {AccountName}: Windows still reports profile data after cleanup.", entry.AccountName);
                continue;
            }

            if (!string.IsNullOrWhiteSpace(entry.LogonSid) &&
                entry.InteractiveSessionId is { } interactiveSessionId)
            {
                try
                {
                    SetInteractiveDesktopAccess(interactiveSessionId, entry.LogonSid, allow: false);
                }
                catch (Exception exception)
                {
                    logger.LogWarning(exception, "Could not revoke desktop access for journaled account {AccountName}; cleanup remains pending.", entry.AccountName);
                    continue;
                }
            }

            journal.Upsert(pendingEntry with { LifecycleState = "ProfileDeleted" });
            if (accountExists)
            {
                var deleteResult = NetUserDel(null, entry.AccountName);
                if (deleteResult != 0 && deleteResult != 2221)
                {
                    logger.LogWarning("Could not remove journaled account {AccountName} (NetUserDel {Result}).", entry.AccountName, deleteResult);
                    continue;
                }
            }

            journal.Remove(entry.DeviceId, entry.SessionId);
            recovered++;
            logger.LogInformation("Recovered journaled customer account {AccountName}, SID {AccountSid}, and its unloaded profile.", entry.AccountName, sid);
        }

        return recovered;
    }

    public async Task StartGameAsync(
        AgentGameLaunchGrant grant,
        Guid deviceId,
        uint interactiveSessionId,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(grant);
        if (!OperatingSystem.IsWindows())
            throw new PlatformNotSupportedException("Disposable Windows customer sessions are available only on Windows.");
        if (deviceId == Guid.Empty || grant.SessionId == Guid.Empty || grant.GameId == Guid.Empty)
            throw new ArgumentException("The authorized game grant is missing its session or game identity.", nameof(grant));
        if (!Path.IsPathFullyQualified(grant.ExecutablePath) ||
            !string.Equals(Path.GetExtension(grant.ExecutablePath), ".exe", StringComparison.OrdinalIgnoreCase) ||
            !File.Exists(grant.ExecutablePath))
            throw new InvalidDataException("The authorized game executable is not available on this PC.");
        if (!Path.IsPathFullyQualified(grant.WorkingDirectory) || !Directory.Exists(grant.WorkingDirectory))
            throw new InvalidDataException("The authorized game working directory is not available on this PC.");
        if (grant.Arguments.IndexOf('\0') >= 0)
            throw new InvalidDataException("The authorized game arguments contain an invalid null character.");

        await gate.WaitAsync(cancellationToken);
        try
        {
            if (activeGame is not null)
            {
                if (!activeGame.Process.HasExited)
                    throw new InvalidOperationException("A game is already running for this customer session.");
                try { lastGameExitCode = activeGame.Process.ExitCode; }
                catch (InvalidOperationException) { }
                CloseActiveGame(activeGame);
                activeGame = null;
            }

            if (customerProfile is not null &&
                (customerProfile.DeviceId != deviceId ||
                 customerProfile.SessionId != grant.SessionId ||
                 customerProfile.InteractiveSessionId != interactiveSessionId))
            {
                // Do not launch a customer's game into a desktop session that
                // has since been signed out, switched, or replaced by another user.
                await EndCurrentSessionCoreAsync();
            }

            customerProfile ??= CreateCustomerProfile(deviceId, grant.SessionId, interactiveSessionId);
            if (customerProfile.SessionId != grant.SessionId)
                throw new InvalidOperationException("The disposable Windows profile does not belong to the authorized session.");

            lastGameExitCode = null;
            activeGame = StartContainedGame(customerProfile, grant);
            try
            {
                journal.Upsert(ToJournalEntry(customerProfile, "Active"));
            }
            catch
            {
                await StopGameCoreAsync();
                throw;
            }
            _ = MonitorGameExitAsync(activeGame);
            logger.LogInformation(
                "Started game {GameId} in disposable customer session {SessionId} (account SID {AccountSid}).",
                grant.GameId,
                grant.SessionId,
                customerProfile.Sid);
        }
        finally
        {
            gate.Release();
        }
    }

    public async Task StopGameAsync(CancellationToken cancellationToken = default)
    {
        await gate.WaitAsync(cancellationToken);
        try
        {
            await StopGameCoreAsync();
        }
        finally
        {
            gate.Release();
        }
    }

    public async Task EndCurrentSessionAsync(CancellationToken cancellationToken = default)
    {
        await gate.WaitAsync(cancellationToken);
        try
        {
            await EndCurrentSessionCoreAsync();
        }
        finally
        {
            gate.Release();
        }
    }

    private async Task EndCurrentSessionCoreAsync()
    {
        // Stop the contained process tree first, even if journal storage is unavailable.
        await StopGameCoreAsync();
        var profile = customerProfile;
        if (profile is null)
        {
            RecoverAbandonedCustomerProfilesCore(CancellationToken.None);
            if (journal.ReadAll().Count > 0)
                throw new InvalidOperationException("A previous customer profile remains unresolved; cleanup is still pending.");
            return;
        }

        journal.Upsert(ToJournalEntry(profile, "CleanupPending"));

        if (profile.ProfileHandle != IntPtr.Zero)
        {
            if (!UnloadUserProfile(profile.Token, profile.ProfileHandle))
                throw NativeFailure("Windows could not unload the disposable customer profile.");
            profile.ProfileHandle = IntPtr.Zero;
        }
        journal.Upsert(ToJournalEntry(profile, "ProfileUnloaded"));

        SetInteractiveDesktopAccess(profile.InteractiveSessionId, profile.LogonSid, allow: false);

        if (!DeleteProfile(profile.Sid, profile.ProfilePath, null))
        {
            var error = Marshal.GetLastWin32Error();
            if (!TryDeleteProfileThroughCim(profile.Sid, profile.ProfilePath, out var fallbackError))
                throw new InvalidOperationException(
                    $"Windows could not delete disposable customer profile SID {profile.Sid} (Win32 {error}); safe CIM cleanup failed: {fallbackError}");
        }

        if (Directory.Exists(profile.ProfilePath) ||
            TryGetRegisteredProfilePath(profile.Sid, out _))
            throw new IOException("Windows still reports data for the disposable customer profile after profile deletion.");

        journal.Upsert(ToJournalEntry(profile, "ProfileDeleted"));

        var deleteResult = NetUserDel(null, profile.UserName);
        if (deleteResult != 0 && deleteResult != 2221)
            throw new InvalidOperationException($"Windows could not remove disposable customer account {profile.UserName} (NetUserDel {deleteResult}).");

        CloseHandle(profile.Token);
        customerProfile = null;
        journal.Remove(profile.DeviceId, profile.SessionId);

        RecoverAbandonedCustomerProfilesCore(CancellationToken.None);
        if (journal.ReadAll().Count > 0)
            throw new InvalidOperationException("One or more journaled customer profiles remain unresolved.");

        logger.LogInformation(
            "Deleted disposable customer account {AccountName} and its Windows profile for session {SessionId}.",
            profile.UserName,
            profile.SessionId);
    }

    private async Task StopGameCoreAsync()
    {
        var game = activeGame;
        if (game is null)
            return;

        activeGame = null;
        game.Job.Dispose(); // JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE terminates the game tree.
        try
        {
            await game.Process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(15));
        }
        catch (TimeoutException)
        {
            try { game.Process.Kill(entireProcessTree: true); }
            catch (InvalidOperationException) { }
            await game.Process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(10));
        }
        finally
        {
            try
            {
                if (game.Process.HasExited)
                    lastGameExitCode = game.Process.ExitCode;
            }
            catch (InvalidOperationException)
            {
            }
            game.Process.Dispose();
        }
    }

    private async Task MonitorGameExitAsync(ActiveGame watched)
    {
        try
        {
            await watched.Process.WaitForExitAsync();
        }
        catch (Exception exception) when (exception is InvalidOperationException or ObjectDisposedException)
        {
        }

        int? exitCode = null;
        try
        {
            if (watched.Process.HasExited)
                exitCode = watched.Process.ExitCode;
        }
        catch (Exception exception) when (exception is InvalidOperationException or ObjectDisposedException)
        {
        }

        await gate.WaitAsync();
        try
        {
            if (ReferenceEquals(activeGame, watched))
            {
                lastGameExitCode = exitCode;
                CloseActiveGame(watched);
                activeGame = null;
                logger.LogInformation(
                    "The customer game process exited with code {ExitCode}; its disposable profile remains available until the paid session ends.",
                    exitCode);
            }
        }
        finally
        {
            gate.Release();
        }
    }

    private static void CloseActiveGame(ActiveGame game)
    {
        game.Job.Dispose();
        game.Process.Dispose();
    }

    private CustomerProfile CreateCustomerProfile(Guid deviceId, Guid sessionId, uint interactiveSessionId)
    {
        if (interactiveSessionId == uint.MaxValue)
            throw new InvalidOperationException("There is no interactive Windows desktop session for the customer game.");

        if (journal.ReadAll().Count > 0)
            throw new InvalidOperationException("A previous customer profile is awaiting verified cleanup.");

        var userName = "GDC_" + Guid.NewGuid().ToString("N")[..12];
        var entry = new CustomerProfileJournalEntry(
            deviceId, sessionId, userName, null, null, interactiveSessionId, null,
            "Provisioning", DateTimeOffset.UtcNow);
        journal.Upsert(entry);

        char[] password;
        try { password = CreateLocalStandardAccount(userName); }
        catch
        {
            journal.Remove(deviceId, sessionId);
            throw;
        }

        IntPtr logonToken = IntPtr.Zero;
        IntPtr primaryToken = IntPtr.Zero;
        IntPtr profileHandle = IntPtr.Zero;
        var profileWasLoaded = false;
        string? profilePath = null;
        string? accountSid = null;
        string? logonSid = null;

        try
        {
            accountSid = TryGetAccountSidByName(userName);
            entry = entry with { Sid = accountSid, LifecycleState = "AccountCreated" };
            journal.Upsert(entry);

            var passwordPointer = AllocatePassword(password);
            try
            {
                if (!LogonUser(userName, Environment.MachineName, passwordPointer, Logon32LogonInteractive,
                        Logon32ProviderDefault, out logonToken))
                    throw NativeFailure("Windows could not create an interactive logon token for the disposable customer account.");
            }
            finally
            {
                ZeroFreePasswordBuffer(passwordPointer, password.Length);
                Array.Clear(password);
            }

            if (!DuplicateTokenEx(logonToken, TokenAllAccess, IntPtr.Zero, SecurityImpersonation,
                    TokenPrimary, out primaryToken))
                throw NativeFailure("Windows could not create a primary token for the disposable customer account.");

            var tokenSessionId = GetTokenSessionId(primaryToken);
            if (tokenSessionId != interactiveSessionId &&
                !SetTokenInformation(primaryToken, TokenSessionId, ref interactiveSessionId, sizeof(uint)))
                throw NativeFailure("Windows could not attach the disposable account token to the Launcher's interactive desktop session.");

            if (IsAdministratorToken(primaryToken))
                throw new InvalidOperationException("The disposable customer account unexpectedly has local administrator privileges.");

            var userNamePointer = Marshal.StringToHGlobalUni(userName);
            try
            {
                var profileInfo = new ProfileInfo
                {
                    Size = (uint)Marshal.SizeOf<ProfileInfo>(),
                    Flags = ProfileNoUi,
                    UserName = userNamePointer
                };
                if (!LoadUserProfile(primaryToken, ref profileInfo))
                    throw NativeFailure("Windows could not load the disposable customer profile.");
                profileWasLoaded = true;
                profileHandle = profileInfo.ProfileHandle;
                if (profileHandle == IntPtr.Zero)
                    throw new InvalidOperationException("Windows reported success without returning a customer profile handle.");
            }
            finally
            {
                Marshal.FreeHGlobal(userNamePointer);
            }

            profilePath = GetUserProfileDirectory(primaryToken);
            if (!Directory.Exists(profilePath))
                throw new IOException("Windows did not create the expected disposable customer profile directory.");

            accountSid ??= GetAccountSid(primaryToken);
            logonSid = GetLogonSid(primaryToken);
            entry = entry with
            {
                Sid = accountSid,
                LogonSid = logonSid,
                ProfilePath = profilePath,
                LifecycleState = "ProfileLoaded",
                UpdatedAtUtc = DateTimeOffset.UtcNow
            };
            journal.Upsert(entry);

            SetInteractiveDesktopAccess(interactiveSessionId, logonSid, allow: true);

            CloseHandle(logonToken);
            logonToken = IntPtr.Zero;
            return new CustomerProfile(
                deviceId, sessionId, userName, accountSid, logonSid,
                interactiveSessionId, primaryToken, profileHandle, profilePath);
        }
        catch
        {
            var profileUnloaded = profileHandle == IntPtr.Zero;
            if (profileHandle != IntPtr.Zero && primaryToken != IntPtr.Zero)
            {
                profileUnloaded = UnloadUserProfile(primaryToken, profileHandle);
                if (profileUnloaded)
                    profileHandle = IntPtr.Zero;
            }

            if (primaryToken != IntPtr.Zero)
                CloseHandle(primaryToken);
            if (logonToken != IntPtr.Zero)
                CloseHandle(logonToken);

            var safeToDeleteAccount = profileUnloaded;
            if (profileWasLoaded && string.IsNullOrWhiteSpace(profilePath))
                safeToDeleteAccount = false;

            if (safeToDeleteAccount && profileWasLoaded)
            {
                accountSid ??= TryGetAccountSidByName(userName);
                if (string.IsNullOrWhiteSpace(accountSid) || string.IsNullOrWhiteSpace(profilePath))
                {
                    safeToDeleteAccount = false;
                }
                else
                {
                    var deleted = DeleteProfile(accountSid, profilePath, null) ||
                                  TryDeleteProfileThroughCim(accountSid, profilePath, out _);
                    if (!deleted || Directory.Exists(profilePath) ||
                        TryGetRegisteredProfilePath(accountSid, out _))
                        safeToDeleteAccount = false;
                }
            }

            if (safeToDeleteAccount && !string.IsNullOrWhiteSpace(logonSid))
            {
                try { SetInteractiveDesktopAccess(interactiveSessionId, logonSid, allow: false); }
                catch (Exception cleanupException)
                {
                    logger.LogWarning(cleanupException, "Could not revoke the partial profile desktop ACL; account remains journaled.");
                    safeToDeleteAccount = false;
                }
            }

            if (safeToDeleteAccount)
            {
                var deleteResult = NetUserDel(null, userName);
                if (deleteResult == 0 || deleteResult == 2221)
                    journal.Remove(deviceId, sessionId);
                else
                    logger.LogWarning("The partial disposable account {AccountName} remains journaled (NetUserDel {Result}).", userName, deleteResult);
            }
            else
            {
                journal.Upsert(entry with { LifecycleState = "CleanupPending" });
                logger.LogError("The partial disposable account {AccountName} remains journaled for safe startup recovery.", userName);
            }

            throw;
        }
    }

    private static char[] CreateLocalStandardAccount(string userName)
    {
        var password = CreateStrongPassword();
        var namePointer = Marshal.StringToHGlobalUni(userName);
        var passwordPointer = AllocatePassword(password);
        var commentPointer = Marshal.StringToHGlobalUni(DisposableAccountComment);
        var buffer = Marshal.AllocHGlobal(Marshal.SizeOf<UserInfo1>());
        var accountCreated = false;
        try
        {
            var info = new UserInfo1
            {
                Name = namePointer,
                Password = passwordPointer,
                Privilege = UserPrivUser,
                Comment = commentPointer,
                Flags = UserFlagScript | UserFlagNormalAccount | UserFlagPasswordNeverExpires
            };
            Marshal.StructureToPtr(info, buffer, false);
            var result = NetUserAdd(null, 1, buffer, out _);
            if (result != 0)
                throw new InvalidOperationException($"Windows could not create a standard customer account (NetUserAdd {result}).");

            accountCreated = true;
            return password;
        }
        finally
        {
            ZeroFreePasswordBuffer(passwordPointer, password.Length);
            Marshal.FreeHGlobal(namePointer);
            Marshal.FreeHGlobal(commentPointer);
            Marshal.FreeHGlobal(buffer);
            if (!accountCreated)
                Array.Clear(password);
        }
    }

    private static char[] CreateStrongPassword()
    {
        const string uppercase = "ABCDEFGHJKLMNPQRSTUVWXYZ";
        const string lowercase = "abcdefghijkmnopqrstuvwxyz";
        const string digits = "23456789";
        const string symbols = "!@#$%^&*()-_=+";
        const string alphabet = uppercase + lowercase + digits + symbols;
        var chars = new char[48];

        // Satisfy Windows local password-complexity policies deterministically.
        chars[0] = uppercase[RandomNumberGenerator.GetInt32(uppercase.Length)];
        chars[1] = lowercase[RandomNumberGenerator.GetInt32(lowercase.Length)];
        chars[2] = digits[RandomNumberGenerator.GetInt32(digits.Length)];
        chars[3] = symbols[RandomNumberGenerator.GetInt32(symbols.Length)];
        for (var index = 4; index < chars.Length; index++)
            chars[index] = alphabet[RandomNumberGenerator.GetInt32(alphabet.Length)];

        // Fisher-Yates shuffle using a cryptographic random source.
        for (var index = chars.Length - 1; index > 0; index--)
        {
            var swapIndex = RandomNumberGenerator.GetInt32(index + 1);
            (chars[index], chars[swapIndex]) = (chars[swapIndex], chars[index]);
        }

        return chars;
    }

    private static IntPtr AllocatePassword(char[] password)
    {
        var pointer = Marshal.AllocHGlobal(checked((password.Length + 1) * sizeof(char)));
        Marshal.Copy(password, 0, pointer, password.Length);
        Marshal.WriteInt16(pointer, password.Length * sizeof(char), 0);
        return pointer;
    }

    private static void ZeroFreePasswordBuffer(IntPtr pointer, int characterCount)
    {
        if (pointer == IntPtr.Zero)
            return;

        for (var index = 0; index <= characterCount; index++)
            Marshal.WriteInt16(pointer, index * sizeof(char), 0);

        Marshal.FreeHGlobal(pointer);
    }

    private static ActiveGame StartContainedGame(CustomerProfile profile, AgentGameLaunchGrant grant)
    {
        var job = CreateJobObject(IntPtr.Zero, null);
        if (job.IsInvalid)
        {
            var error = Marshal.GetLastWin32Error();
            job.Dispose();
            throw new Win32Exception(error, "Windows could not create a game process containment job.");
        }

        IntPtr environment = IntPtr.Zero;
        IntPtr desktop = IntPtr.Zero;
        ProcessInformation processInfo = default;
        var processCreated = false;
        var processResumed = false;
        Process? process = null;

        try
        {
            var limits = new JobObjectExtendedLimitInformation
            {
                BasicLimitInformation = new JobObjectBasicLimitInformation
                {
                    LimitFlags = JobObjectLimitKillOnJobClose
                }
            };
            if (!SetInformationJobObject(job, JobObjectExtendedLimitInformationClass, ref limits,
                    checked((uint)Marshal.SizeOf<JobObjectExtendedLimitInformation>())))
                throw NativeFailure("Windows could not enable automatic cleanup for the customer game process tree.");

            if (!CreateEnvironmentBlock(out var baseEnvironment, profile.Token, false))
                throw NativeFailure("Windows could not create the disposable customer's process environment.");

            try
            {
                var profileEnvironment = ReadEnvironmentBlock(baseEnvironment);
                var localAppData = Path.Combine(profile.ProfilePath, "AppData", "Local");
                var roamingAppData = Path.Combine(profile.ProfilePath, "AppData", "Roaming");
                var tempDirectory = Path.Combine(localAppData, "Temp");
                var gameDeskData = Path.Combine(localAppData, "GameDesk", "SessionData");
                var cacheDirectory = Path.Combine(localAppData, "GameDesk", "Cache");
                Directory.CreateDirectory(tempDirectory);
                Directory.CreateDirectory(gameDeskData);
                Directory.CreateDirectory(cacheDirectory);

                profileEnvironment["USERPROFILE"] = profile.ProfilePath;
                profileEnvironment["APPDATA"] = roamingAppData;
                profileEnvironment["LOCALAPPDATA"] = localAppData;
                profileEnvironment["TEMP"] = tempDirectory;
                profileEnvironment["TMP"] = tempDirectory;
                profileEnvironment["GAMEDESK_SESSION_DATA"] = gameDeskData;
                profileEnvironment["XDG_CACHE_HOME"] = cacheDirectory;
                environment = BuildEnvironmentBlock(profileEnvironment);
            }
            finally
            {
                DestroyEnvironmentBlock(baseEnvironment);
            }

            // The Agent is a Session 0 service. Once the customer token has
            // been retargeted, bind the process to that interactive session's desktop.
            if (GetTokenSessionId(profile.Token) != 0)
                desktop = Marshal.StringToHGlobalUni(@"winsta0\default");
            var startupInfo = new StartupInfo
            {
                Size = Marshal.SizeOf<StartupInfo>(),
                Desktop = desktop
            };
            var commandLine = new StringBuilder(QuoteWindowsArgument(grant.ExecutablePath) +
                (string.IsNullOrWhiteSpace(grant.Arguments) ? string.Empty : " " + grant.Arguments));

            if (!CreateProcessAsUser(profile.Token, grant.ExecutablePath, commandLine,
                    IntPtr.Zero, IntPtr.Zero, false,
                    CreateSuspended | CreateUnicodeEnvironment,
                    environment, grant.WorkingDirectory, ref startupInfo, out processInfo))
                throw NativeFailure("Windows could not launch the approved game under the disposable customer account.");

            processCreated = true;
            if (!AssignProcessToJobObject(job, processInfo.Process))
                throw NativeFailure("Windows could not contain the customer game before its first instruction.");

            process = Process.GetProcessById(checked((int)processInfo.ProcessId));
            if (ResumeThread(processInfo.Thread) == uint.MaxValue)
                throw NativeFailure("Windows could not resume the contained customer game process.");

            processResumed = true;
            return new ActiveGame(process, job);
        }
        catch
        {
            process?.Dispose();
            if (processCreated && !processResumed)
            {
                TerminateProcess(processInfo.Process, 1);
                WaitForSingleObject(processInfo.Process, 5_000);
            }
            job.Dispose();
            throw;
        }
        finally
        {
            if (processInfo.Thread != IntPtr.Zero)
                CloseHandle(processInfo.Thread);
            if (processInfo.Process != IntPtr.Zero)
                CloseHandle(processInfo.Process);
            if (environment != IntPtr.Zero)
                Marshal.FreeHGlobal(environment);
            if (desktop != IntPtr.Zero)
                Marshal.FreeHGlobal(desktop);
        }
    }

    private static Dictionary<string, string> ReadEnvironmentBlock(IntPtr block)
    {
        var values = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        var offset = 0;
        while (true)
        {
            var start = offset;
            while (Marshal.ReadInt16(block, offset * sizeof(char)) != 0)
                offset++;
            if (offset == start)
                break;

            var entry = Marshal.PtrToStringUni(block + start * sizeof(char), offset - start)!;
            var separator = entry.IndexOf('=', entry.StartsWith('=') ? 1 : 0);
            if (separator > 0)
                values[entry[..separator]] = entry[(separator + 1)..];
            offset++;
        }
        return values;
    }

    private static IntPtr BuildEnvironmentBlock(IDictionary<string, string> values)
    {
        var block = string.Join("\0", values
            .OrderBy(pair => pair.Key, StringComparer.OrdinalIgnoreCase)
            .Select(pair => pair.Key + "=" + pair.Value)) + "\0\0";
        return Marshal.StringToHGlobalUni(block);
    }

    private static string QuoteWindowsArgument(string value)
    {
        if (value.Length > 0 && !value.Any(char.IsWhiteSpace) && !value.Contains('"'))
            return value;

        var result = new StringBuilder(value.Length + 2);
        result.Append('"');
        var backslashes = 0;
        foreach (var character in value)
        {
            if (character == '\\')
            {
                backslashes++;
                continue;
            }
            if (character == '"')
            {
                result.Append('\\', backslashes * 2 + 1);
                result.Append('"');
                backslashes = 0;
                continue;
            }
            result.Append('\\', backslashes);
            backslashes = 0;
            result.Append(character);
        }
        result.Append('\\', backslashes * 2);
        result.Append('"');
        return result.ToString();
    }

    private static string GetUserProfileDirectory(IntPtr token)
    {
        uint required = 0;
        GetUserProfileDirectory(token, null, ref required);
        if (required == 0)
            throw NativeFailure("Windows did not return the disposable customer profile path.");
        var path = new StringBuilder(checked((int)required));
        if (!GetUserProfileDirectory(token, path, ref required))
            throw NativeFailure("Windows could not read the disposable customer profile path.");
        return Path.GetFullPath(path.ToString());
    }

    private static uint GetTokenSessionId(IntPtr token)
    {
        if (!GetTokenInformation(token, TokenSessionId, out var sessionId, sizeof(uint), out var returnedLength) ||
            returnedLength != sizeof(uint))
            throw NativeFailure("Windows could not read the disposable customer token's interactive session ID.");
        return sessionId;
    }

    private static string GetAccountSid(IntPtr token)
    {
        using var identity = new System.Security.Principal.WindowsIdentity(token);
        return identity.User?.Value
            ?? throw new InvalidOperationException("Windows did not return the disposable account SID.");
    }

    private static string? TryGetAccountSidByName(string userName)
    {
        try
        {
            var account = new System.Security.Principal.NTAccount(Environment.MachineName, userName);
            return ((System.Security.Principal.SecurityIdentifier)account.Translate(
                typeof(System.Security.Principal.SecurityIdentifier))).Value;
        }
        catch (SystemException)
        {
            return null;
        }
    }

    private static string GetLogonSid(IntPtr token)
    {
        uint required = 0;
        GetTokenInformationBuffer(token, TokenGroups, IntPtr.Zero, 0, out required);
        var sizeError = Marshal.GetLastWin32Error();
        if (required == 0 && sizeError != 122)
            throw new Win32Exception(sizeError, "Windows could not size the temporary account token groups.");

        var buffer = Marshal.AllocHGlobal(checked((int)required));
        try
        {
            if (!GetTokenInformationBuffer(token, TokenGroups, buffer, required, out required))
                throw NativeFailure("Windows could not read the temporary account token groups.");

            var groupCount = unchecked((uint)Marshal.ReadInt32(buffer));
            var firstGroupOffset = Marshal.OffsetOf<TokenGroupsHeader>(nameof(TokenGroupsHeader.FirstGroup)).ToInt32();
            var groupSize = Marshal.SizeOf<SidAndAttributes>();

            for (var index = 0; index < groupCount; index++)
            {
                var entry = IntPtr.Add(buffer, checked(firstGroupOffset + (int)index * groupSize));
                var sidPointer = Marshal.ReadIntPtr(entry);
                var attributes = unchecked((uint)Marshal.ReadInt32(entry, IntPtr.Size));
                if (sidPointer != IntPtr.Zero && (attributes & SeGroupLogonId) == SeGroupLogonId)
                    return new System.Security.Principal.SecurityIdentifier(sidPointer).Value;
            }

            throw new InvalidOperationException("Windows did not include a unique logon SID in the disposable customer token.");
        }
        finally
        {
            Marshal.FreeHGlobal(buffer);
        }
    }

    private static bool IsAdministratorToken(IntPtr primaryToken)
    {
        if (!DuplicateTokenEx(
                primaryToken,
                TokenQuery,
                IntPtr.Zero,
                SecurityImpersonation,
                TokenImpersonation,
                out var impersonationToken))
            throw NativeFailure("Windows could not create an impersonation token to verify customer group membership.");

        try
        {
            if (!ConvertStringSidToSid("S-1-5-32-544", out var administratorsSid))
                throw NativeFailure("Windows could not resolve the local Administrators group SID.");
            try
            {
                // CheckTokenMembership requires an impersonation token, not the
                // primary token that CreateProcessAsUser will later consume.
                if (!CheckTokenMembership(impersonationToken, administratorsSid, out var isMember))
                    throw NativeFailure("Windows could not verify the disposable account's local group membership.");
                return isMember;
            }
            finally
            {
                LocalFree(administratorsSid);
            }
        }
        finally
        {
            CloseHandle(impersonationToken);
        }
    }

    private static void SetInteractiveDesktopAccess(uint sessionId, string logonSid, bool allow)
    {
        if (!OperatingSystem.IsWindows())
            throw new PlatformNotSupportedException("Interactive Windows desktop ACLs are available only on Windows.");
        if (sessionId == 0 || sessionId == uint.MaxValue)
            throw new InvalidOperationException("A valid interactive desktop session is required to change customer desktop access.");
        if (!System.Text.RegularExpressions.Regex.IsMatch(logonSid, @"^S-1-5-5-\d+-\d+$"))
            throw new ArgumentException("The disposable customer Logon SID is invalid.", nameof(logonSid));

        var resultPath = Path.Combine(
            Path.GetTempPath(),
            "GameDesk-DesktopAcl-" + Guid.NewGuid().ToString("N") + ".log");
        var safeResultPath = resultPath.Replace("'", "''", StringComparison.Ordinal);
        var script = $$"""
            $ErrorActionPreference = 'Stop'
            $sid = '{{logonSid}}'
            $resultPath = '{{safeResultPath}}'
            $allow = {{(allow ? "$true" : "$false")}}
            $expectedSessionId = {{sessionId}}
            try {
                $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
                if ($identity.User.Value -ne 'S-1-5-18') { throw 'The desktop ACL helper is not running as LocalSystem.' }
                $actualSessionId = [Diagnostics.Process]::GetCurrentProcess().SessionId
                if ($actualSessionId -ne $expectedSessionId) { throw "Desktop ACL helper session mismatch: expected $expectedSessionId, got $actualSessionId." }
                Add-Type -TypeDefinition @'
            using System;
            using System.ComponentModel;
            using System.Runtime.InteropServices;
            using System.Security.AccessControl;
            using System.Security.Principal;

            public static class GameDeskInteractiveDesktopAcl
            {
                private const uint DaclSecurityInformation = 0x00000004;
                // Microsoft’s interactive-process model requires the logon SID
                // to receive the full WinSta0/Default access masks. These ACEs
                // are scoped to one random temporary logon SID and revoked when
                // that customer profile is torn down.
                private const uint WindowStationAllAccess = 0x000F037F;
                private const uint DesktopAllAccess = 0x000F01FF;
                private const int WindowStationCustomerAccess = 0x000F037F;
                private const int DesktopCustomerAccess = 0x000F01FF;
                private const int ErrorInsufficientBuffer = 122;

                [DllImport("user32.dll", EntryPoint = "OpenWindowStationW", CharSet = CharSet.Unicode, SetLastError = true)]
                private static extern IntPtr OpenWindowStation(string name, bool inherit, uint desiredAccess);

                [DllImport("user32.dll", SetLastError = true)]
                [return: MarshalAs(UnmanagedType.Bool)]
                private static extern bool SetProcessWindowStation(IntPtr windowStation);

                [DllImport("user32.dll", EntryPoint = "OpenDesktopW", CharSet = CharSet.Unicode, SetLastError = true)]
                private static extern IntPtr OpenDesktop(string name, uint flags, bool inherit, uint desiredAccess);

                [DllImport("user32.dll", SetLastError = true)]
                [return: MarshalAs(UnmanagedType.Bool)]
                private static extern bool CloseWindowStation(IntPtr windowStation);

                [DllImport("user32.dll", SetLastError = true)]
                [return: MarshalAs(UnmanagedType.Bool)]
                private static extern bool CloseDesktop(IntPtr desktop);

                [DllImport("advapi32.dll", SetLastError = true)]
                private static extern uint GetSecurityInfo(
                    IntPtr handle, int objectType, uint securityInformation,
                    IntPtr owner, IntPtr group, out IntPtr dacl,
                    IntPtr sacl, out IntPtr securityDescriptor);

                [DllImport("advapi32.dll", SetLastError = true)]
                private static extern uint SetSecurityInfo(
                    IntPtr handle, int objectType, uint securityInformation,
                    IntPtr owner, IntPtr group, IntPtr dacl, IntPtr sacl);

                [DllImport("user32.dll", SetLastError = true)]
                [return: MarshalAs(UnmanagedType.Bool)]
                private static extern bool GetUserObjectSecurity(
                    IntPtr handle, ref uint requestedInformation, IntPtr securityDescriptor,
                    uint length, out uint needed);

                [DllImport("user32.dll", SetLastError = true)]
                [return: MarshalAs(UnmanagedType.Bool)]
                private static extern bool SetUserObjectSecurity(
                    IntPtr handle, ref uint securityInformation, IntPtr securityDescriptor);

                [DllImport("kernel32.dll", EntryPoint = "LocalFree")]
                private static extern IntPtr LocalFree(IntPtr memory);

                public static void Apply(string sidText, bool allow)
                {
                    var sid = new SecurityIdentifier(sidText);
                    var station = OpenWindowStation("WinSta0", false, WindowStationAllAccess);
                    if (station == IntPtr.Zero)
                        throw new Win32Exception(Marshal.GetLastWin32Error(), "OpenWindowStation(WinSta0) failed.");

                    try
                    {
                        if (!SetProcessWindowStation(station))
                            throw new Win32Exception(Marshal.GetLastWin32Error(), "SetProcessWindowStation(WinSta0) failed.");

                        var desktop = OpenDesktop("Default", 0, false, DesktopAllAccess);
                        if (desktop == IntPtr.Zero)
                            throw new Win32Exception(Marshal.GetLastWin32Error(), "OpenDesktop(Default) failed.");

                        try
                        {
                            if (allow)
                            {
                                UpdateWindowStationDacl(station, sid, WindowStationCustomerAccess, true);
                                try
                                {
                                    UpdateDesktopDacl(desktop, sid, DesktopCustomerAccess, true);
                                }
                                catch
                                {
                                    try { UpdateWindowStationDacl(station, sid, (int)WindowStationAllAccess, false); }
                                    catch { }
                                    throw;
                                }
                            }
                            else
                            {
                                UpdateDesktopDacl(desktop, sid, DesktopCustomerAccess, false);
                                UpdateWindowStationDacl(station, sid, WindowStationCustomerAccess, false);
                            }
                        }
                        finally
                        {
                            CloseDesktop(desktop);
                        }
                    }
                    finally
                    {
                        CloseWindowStation(station);
                    }
                }

                private static RawAcl MutateAcl(RawAcl acl, SecurityIdentifier sid, int mask, bool add)
                {
                    for (var index = acl.Count - 1; index >= 0; index--)
                    {
                        CommonAce ace = acl[index] as CommonAce;
                        if (ace != null &&
                            ace.AceQualifier == AceQualifier.AccessAllowed &&
                            ace.SecurityIdentifier.Equals(sid))
                            acl.RemoveAce(index);
                    }

                    if (add)
                    {
                        var insertionIndex = 0;
                        while (insertionIndex < acl.Count)
                        {
                            QualifiedAce existing = acl[insertionIndex] as QualifiedAce;
                            if (existing == null ||
                                existing.AceQualifier != AceQualifier.AccessDenied ||
                                (existing.AceFlags & AceFlags.Inherited) != 0)
                                break;
                            insertionIndex++;
                        }

                        acl.InsertAce(insertionIndex, new CommonAce(
                            AceFlags.None, AceQualifier.AccessAllowed, mask, sid,
                            isCallback: false, opaque: null));
                    }

                    return acl;
                }

                // Window stations are securable objects of type SE_WINDOW_OBJECT.
                // Use GetSecurityInfo/SetSecurityInfo for their DACL.
                private static void UpdateWindowStationDacl(IntPtr handle, SecurityIdentifier sid, int mask, bool add)
                {
                    const int SeWindowObject = 7;
                    IntPtr currentDacl;
                    IntPtr securityDescriptor;
                    uint status = GetSecurityInfo(
                        handle, SeWindowObject, DaclSecurityInformation,
                        IntPtr.Zero, IntPtr.Zero, out currentDacl,
                        IntPtr.Zero, out securityDescriptor);
                    if (status != 0)
                        throw new Win32Exception((int)status, "GetSecurityInfo could not read the WinSta0 DACL.");

                    try
                    {
                        // A NULL DACL already grants unrestricted access. Preserve it.
                        if (currentDacl == IntPtr.Zero)
                            return;

                        var aclLength = unchecked((ushort)Marshal.ReadInt16(currentDacl, 2));
                        if (aclLength < 8)
                            throw new InvalidOperationException("Windows returned an invalid window-station ACL.");

                        var bytes = new byte[aclLength];
                        Marshal.Copy(currentDacl, bytes, 0, aclLength);
                        var acl = MutateAcl(new RawAcl(bytes, 0), sid, mask, add);
                        var updatedBytes = new byte[acl.BinaryLength];
                        acl.GetBinaryForm(updatedBytes, 0);
                        var updatedBuffer = Marshal.AllocHGlobal(updatedBytes.Length);
                        try
                        {
                            Marshal.Copy(updatedBytes, 0, updatedBuffer, updatedBytes.Length);
                            status = SetSecurityInfo(
                                handle, SeWindowObject, DaclSecurityInformation,
                                IntPtr.Zero, IntPtr.Zero, updatedBuffer, IntPtr.Zero);
                            if (status != 0)
                                throw new Win32Exception((int)status, "SetSecurityInfo could not update the WinSta0 DACL.");
                        }
                        finally
                        {
                            Marshal.FreeHGlobal(updatedBuffer);
                        }
                    }
                    finally
                    {
                        if (securityDescriptor != IntPtr.Zero)
                            LocalFree(securityDescriptor);
                    }
                }

                // Desktops use GetUserObjectSecurity/SetUserObjectSecurity and self-relative descriptors.
                private static void UpdateDesktopDacl(IntPtr handle, SecurityIdentifier sid, int mask, bool add)
                {
                    uint requested = DaclSecurityInformation;
                    uint needed = 0;
                    GetUserObjectSecurity(handle, ref requested, IntPtr.Zero, 0, out needed);
                    var firstError = Marshal.GetLastWin32Error();
                    if (needed == 0 && firstError != ErrorInsufficientBuffer)
                        throw new Win32Exception(firstError, "GetUserObjectSecurity could not size the Default desktop security descriptor.");

                    var descriptorBuffer = Marshal.AllocHGlobal(checked((int)needed));
                    try
                    {
                        if (!GetUserObjectSecurity(handle, ref requested, descriptorBuffer, needed, out needed))
                            throw new Win32Exception(Marshal.GetLastWin32Error(), "GetUserObjectSecurity could not read the Default desktop DACL.");

                        var bytes = new byte[needed];
                        Marshal.Copy(descriptorBuffer, bytes, 0, checked((int)needed));
                        var current = new RawSecurityDescriptor(bytes, 0);

                        // A NULL DACL already grants unrestricted access. Preserve it.
                        if (current.DiscretionaryAcl == null)
                            return;

                        var acl = MutateAcl(current.DiscretionaryAcl, sid, mask, add);
                        var updated = new RawSecurityDescriptor(
                            current.ControlFlags | ControlFlags.DiscretionaryAclPresent,
                            current.Owner,
                            current.Group,
                            current.SystemAcl,
                            acl);
                        var updatedBytes = new byte[updated.BinaryLength];
                        updated.GetBinaryForm(updatedBytes, 0);
                        var updatedBuffer = Marshal.AllocHGlobal(updatedBytes.Length);
                        try
                        {
                            Marshal.Copy(updatedBytes, 0, updatedBuffer, updatedBytes.Length);
                            if (!SetUserObjectSecurity(handle, ref requested, updatedBuffer))
                                throw new Win32Exception(Marshal.GetLastWin32Error(), "SetUserObjectSecurity could not update the Default desktop DACL.");
                        }
                        finally
                        {
                            Marshal.FreeHGlobal(updatedBuffer);
                        }
                    }
                    finally
                    {
                        Marshal.FreeHGlobal(descriptorBuffer);
                    }
                }
            }
            '@

                [GameDeskInteractiveDesktopAcl]::Apply($sid, $allow)
                [IO.File]::WriteAllText($resultPath, 'OK')
            }
            catch {
                [IO.File]::WriteAllText($resultPath, $_.ToString() + [Environment]::NewLine + $_.ScriptStackTrace)
                exit 1
            }
            """;

        var powershell = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.Windows),
            "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        if (!File.Exists(powershell))
            throw new FileNotFoundException("Windows PowerShell is required to update the interactive desktop ACL.", powershell);

        var encoded = Convert.ToBase64String(Encoding.Unicode.GetBytes(script));
        IntPtr serviceToken = IntPtr.Zero;
        IntPtr systemToken = IntPtr.Zero;
        IntPtr environment = IntPtr.Zero;
        IntPtr desktopName = IntPtr.Zero;
        ProcessInformation processInfo = default;

        try
        {
            if (!OpenProcessToken(GetCurrentProcess(), TokenAllAccess, out serviceToken))
                throw NativeFailure("Windows could not open the LocalSystem service token for the desktop ACL helper.");
            if (!DuplicateTokenEx(serviceToken, TokenAllAccess, IntPtr.Zero, SecurityImpersonation,
                    TokenPrimary, out systemToken))
                throw NativeFailure("Windows could not duplicate the LocalSystem token for the desktop ACL helper.");
            if (!SetTokenInformation(systemToken, TokenSessionId, ref sessionId, sizeof(uint)))
                throw NativeFailure("Windows could not assign the desktop ACL helper to the customer's interactive session.");
            if (!CreateEnvironmentBlock(out environment, systemToken, false))
                throw NativeFailure("Windows could not create the LocalSystem environment for the desktop ACL helper.");

            var startupInfo = new StartupInfo { Size = Marshal.SizeOf<StartupInfo>() };
            desktopName = Marshal.StringToHGlobalUni(@"winsta0\default");
            startupInfo.Desktop = desktopName;

            var commandLine = new StringBuilder(
                QuoteWindowsArgument(powershell) +
                " -NoLogo -NoProfile -NonInteractive -WindowStyle Hidden -EncodedCommand " +
                encoded);
            if (!CreateProcessAsUser(systemToken, powershell, commandLine,
                    IntPtr.Zero, IntPtr.Zero, false,
                    CreateUnicodeEnvironment | CreateNoWindow,
                    environment, Path.GetDirectoryName(powershell)!, ref startupInfo, out processInfo))
                throw NativeFailure("Windows could not start the LocalSystem helper in the customer's interactive desktop session.");

            var waitResult = WaitForSingleObject(processInfo.Process, 30_000);
            if (waitResult != 0)
            {
                TerminateProcess(processInfo.Process, 1);
                WaitForSingleObject(processInfo.Process, 5_000);
                throw new TimeoutException("The LocalSystem desktop ACL helper timed out.");
            }

            if (!GetExitCodeProcess(processInfo.Process, out var exitCode))
                throw NativeFailure("Windows could not read the desktop ACL helper exit code.");

            var detail = File.Exists(resultPath) ? File.ReadAllText(resultPath) : "No helper diagnostic file was produced.";
            if (exitCode != 0 || !string.Equals(detail.Trim(), "OK", StringComparison.Ordinal))
                throw new InvalidOperationException(
                    $"Windows could not {(allow ? "grant" : "revoke")} the disposable customer access to WinSta0\\Default (helper exit {exitCode}): {detail}");
        }
        finally
        {
            if (processInfo.Thread != IntPtr.Zero)
                CloseHandle(processInfo.Thread);
            if (processInfo.Process != IntPtr.Zero)
                CloseHandle(processInfo.Process);
            if (desktopName != IntPtr.Zero)
                Marshal.FreeHGlobal(desktopName);
            if (environment != IntPtr.Zero)
                DestroyEnvironmentBlock(environment);
            if (systemToken != IntPtr.Zero)
                CloseHandle(systemToken);
            if (serviceToken != IntPtr.Zero)
                CloseHandle(serviceToken);
            try { File.Delete(resultPath); } catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }

    private static IReadOnlyList<(string Name, string Comment)> EnumerateDisposableCustomerAccounts()
    {
        var matches = new List<(string Name, string Comment)>();
        uint resumeHandle = 0;

        do
        {
            var status = NetUserEnum(
                null,
                1,
                UserFilterNormalAccount,
                out var buffer,
                uint.MaxValue,
                out var entriesRead,
                out _,
                ref resumeHandle);

            if (status != 0 && status != ErrorMoreData)
                throw new Win32Exception(status, "Windows could not enumerate local accounts for GameDesk crash recovery.");

            try
            {
                var entrySize = Marshal.SizeOf<UserInfo1>();
                for (var index = 0; index < entriesRead; index++)
                {
                    var entryPointer = IntPtr.Add(buffer, checked((int)index * entrySize));
                    var account = Marshal.PtrToStructure<UserInfo1>(entryPointer);
                    var name = Marshal.PtrToStringUni(account.Name);
                    var comment = Marshal.PtrToStringUni(account.Comment) ?? string.Empty;

                    if (IsDisposableCustomerAccountName(name) &&
                        string.Equals(comment, DisposableAccountComment, StringComparison.Ordinal))
                        matches.Add((name!, comment));
                }
            }
            finally
            {
                if (buffer != IntPtr.Zero)
                    NetApiBufferFree(buffer);
            }

            if (status == 0)
                break;
        }
        while (true);

        return matches;
    }

    private static bool IsDisposableCustomerAccountName(string? name) =>
        name is { Length: 16 } &&
        name.StartsWith("GDC_", StringComparison.Ordinal) &&
        name.AsSpan(4).ToString().All(Uri.IsHexDigit);

    private static string GetProfilesDirectory()
    {
        using var profileList = Registry.LocalMachine.OpenSubKey(ProfileListRegistryPath, writable: false);
        var configuredPath = profileList?.GetValue(
            "ProfilesDirectory",
            null,
            RegistryValueOptions.DoNotExpandEnvironmentNames) as string;

        if (string.IsNullOrWhiteSpace(configuredPath))
        {
            var systemDrive = Environment.GetEnvironmentVariable("SystemDrive");
            if (string.IsNullOrWhiteSpace(systemDrive))
                throw new InvalidOperationException("Windows did not expose a trusted local user-profile directory.");
            configuredPath = Path.Combine(systemDrive, "Users");
        }

        var profilesDirectory = Path.GetFullPath(Environment.ExpandEnvironmentVariables(configuredPath));
        if (!Path.IsPathFullyQualified(profilesDirectory) || !Directory.Exists(profilesDirectory))
            throw new InvalidOperationException("The configured Windows user-profile directory could not be verified.");
        return profilesDirectory;
    }

    private static bool TryGetRegisteredProfilePath(string sid, out string? profilePath)
    {
        using var profileKey = Registry.LocalMachine.OpenSubKey(
            ProfileListRegistryPath + "\\" + sid,
            writable: false);
        if (profileKey is null)
        {
            profilePath = null;
            return false;
        }

        var configuredPath = profileKey.GetValue(
            "ProfileImagePath",
            null,
            RegistryValueOptions.DoNotExpandEnvironmentNames) as string;
        profilePath = string.IsNullOrWhiteSpace(configuredPath)
            ? null
            : Path.GetFullPath(Environment.ExpandEnvironmentVariables(configuredPath));
        return true;
    }

    private static bool IsPathWithin(string candidate, string parent)
    {
        var fullCandidate = Path.TrimEndingDirectorySeparator(Path.GetFullPath(candidate));
        var fullParent = Path.TrimEndingDirectorySeparator(Path.GetFullPath(parent));
        return !string.Equals(fullCandidate, fullParent, StringComparison.OrdinalIgnoreCase) &&
               fullCandidate.StartsWith(fullParent + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);
    }

    private static bool PathsEqual(string left, string right) =>
        string.Equals(
            Path.TrimEndingDirectorySeparator(Path.GetFullPath(left)),
            Path.TrimEndingDirectorySeparator(Path.GetFullPath(right)),
            StringComparison.OrdinalIgnoreCase);

    private static bool TryDeleteProfileThroughCim(string sid, string profilePath, out string failure)
    {
        var safeSid = sid.Replace("'", "''", StringComparison.Ordinal);
        var safeProfilePath = profilePath.Replace("'", "''", StringComparison.Ordinal);
        var script = $$"""
            $ErrorActionPreference = 'Stop'
            $sid = '{{safeSid}}'
            $expectedPath = [IO.Path]::GetFullPath('{{safeProfilePath}}')
            if ($sid -notmatch '^S-1-5-21-(\d+-){2}\d+-\d+) { throw 'Invalid local account SID.' }
            $profile = Get-CimInstance -ClassName Win32_UserProfile -Filter "SID='$sid'"
            if ($null -eq $profile) { exit 0 }
            if ($profile.SID -ne $sid -or $profile.Special -or $profile.Loaded -or [int]$profile.RefCount -gt 0) {
                throw 'The exact customer profile is special, loaded, or still referenced.'
            }
            $actualPath = [IO.Path]::GetFullPath([string]$profile.LocalPath)
            if (-not [string]::Equals($actualPath, $expectedPath, [StringComparison]::OrdinalIgnoreCase)) {
                throw 'The Windows profile path did not match the expected exact path.'
            }
            Remove-CimInstance -InputObject $profile -ErrorAction Stop
            """;
        var powershell = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.Windows),
            "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        if (!File.Exists(powershell))
        {
            failure = "Windows PowerShell is not installed.";
            return false;
        }

        var encoded = Convert.ToBase64String(Encoding.Unicode.GetBytes(script));
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = powershell,
            UseShellExecute = false,
            CreateNoWindow = true,
            ArgumentList = { "-NoLogo", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded }
        });
        if (process is null)
        {
            failure = "Windows could not start the safe CIM cleanup command.";
            return false;
        }

        if (!process.WaitForExit(20_000))
        {
            process.Kill(entireProcessTree: true);
            failure = "Windows timed out while deleting the exact customer profile through CIM.";
            return false;
        }
        failure = process.ExitCode == 0 ? string.Empty : $"CIM cleanup exited with code {process.ExitCode}.";
        return process.ExitCode == 0;
    }

    private static InvalidOperationException NativeFailure(string message) =>
        new($"{message} (Win32 {Marshal.GetLastWin32Error()}).");

    public async ValueTask DisposeAsync()
    {
        try { await EndCurrentSessionAsync(); }
        catch (Exception exception)
        {
            logger.LogError(exception, "The disposable customer session could not be fully removed during Agent shutdown.");
        }
    }

    private static CustomerProfileJournalEntry ToJournalEntry(CustomerProfile profile, string lifecycleState) =>
        new(profile.DeviceId, profile.SessionId, profile.UserName, profile.Sid, profile.LogonSid,
            profile.InteractiveSessionId, profile.ProfilePath, lifecycleState, DateTimeOffset.UtcNow);

    private sealed class CustomerProfile(
        Guid deviceId,
        Guid sessionId,
        string userName,
        string sid,
        string logonSid,
        uint interactiveSessionId,
        IntPtr token,
        IntPtr profileHandle,
        string profilePath)
    {
        public Guid DeviceId { get; } = deviceId;
        public Guid SessionId { get; } = sessionId;
        public string UserName { get; } = userName;
        public string Sid { get; } = sid;
        public string LogonSid { get; } = logonSid;
        public uint InteractiveSessionId { get; } = interactiveSessionId;
        public IntPtr Token { get; } = token;
        public IntPtr ProfileHandle { get; set; } = profileHandle;
        public string ProfilePath { get; } = profilePath;
    }

    private sealed record ActiveGame(Process Process, SafeJobHandle Job);

    [StructLayout(LayoutKind.Sequential)]
    private struct SidAndAttributes
    {
        public IntPtr Sid;
        public uint Attributes;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct TokenGroupsHeader
    {
        public uint GroupCount;
        public SidAndAttributes FirstGroup;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct UserInfo1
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
    private struct ProfileInfo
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

    [StructLayout(LayoutKind.Sequential)]
    private struct StartupInfo
    {
        public int Size;
        public IntPtr Reserved;
        public IntPtr Desktop;
        public IntPtr Title;
        public int X;
        public int Y;
        public int XSize;
        public int YSize;
        public int XCountChars;
        public int YCountChars;
        public int FillAttribute;
        public int Flags;
        public ushort ShowWindow;
        public ushort Reserved2Size;
        public IntPtr Reserved2;
        public IntPtr StandardInput;
        public IntPtr StandardOutput;
        public IntPtr StandardError;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ProcessInformation
    {
        public IntPtr Process;
        public IntPtr Thread;
        public uint ProcessId;
        public uint ThreadId;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JobObjectBasicLimitInformation
    {
        public long PerProcessUserTimeLimit;
        public long PerJobUserTimeLimit;
        public uint LimitFlags;
        public UIntPtr MinimumWorkingSetSize;
        public UIntPtr MaximumWorkingSetSize;
        public uint ActiveProcessLimit;
        public UIntPtr Affinity;
        public uint PriorityClass;
        public uint SchedulingClass;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct IoCounters
    {
        public ulong ReadOperationCount;
        public ulong WriteOperationCount;
        public ulong OtherOperationCount;
        public ulong ReadTransferCount;
        public ulong WriteTransferCount;
        public ulong OtherTransferCount;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JobObjectExtendedLimitInformation
    {
        public JobObjectBasicLimitInformation BasicLimitInformation;
        public IoCounters IoInfo;
        public UIntPtr ProcessMemoryLimit;
        public UIntPtr JobMemoryLimit;
        public UIntPtr PeakProcessMemoryUsed;
        public UIntPtr PeakJobMemoryUsed;
    }

    private sealed class SafeJobHandle() : SafeHandleZeroOrMinusOneIsInvalid(true)
    {
        protected override bool ReleaseHandle() => CloseHandle(handle);
    }

    [DllImport("netapi32.dll", CharSet = CharSet.Unicode)]
    private static extern int NetUserAdd(string? serverName, uint level, IntPtr buffer, out uint parameterError);

    [DllImport("netapi32.dll", CharSet = CharSet.Unicode)]
    private static extern int NetUserDel(string? serverName, string userName);

    [DllImport("netapi32.dll", CharSet = CharSet.Unicode)]
    private static extern int NetUserEnum(
        string? serverName,
        uint level,
        uint filter,
        out IntPtr buffer,
        uint preferredMaximumLength,
        out uint entriesRead,
        out uint totalEntries,
        ref uint resumeHandle);

    [DllImport("netapi32.dll")]
    private static extern int NetApiBufferFree(IntPtr buffer);

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool LogonUser(string userName, string domain, IntPtr password,
        int logonType, int logonProvider, out IntPtr token);

    [DllImport("kernel32.dll")]
    private static extern IntPtr GetCurrentProcess();

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool OpenProcessToken(IntPtr processHandle, uint desiredAccess, out IntPtr tokenHandle);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DuplicateTokenEx(IntPtr existingToken, uint desiredAccess,
        IntPtr tokenAttributes, int impersonationLevel, int tokenType, out IntPtr newToken);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetTokenInformation(IntPtr token, int tokenInformationClass,
        ref uint tokenInformation, uint tokenInformationLength);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetTokenInformation(IntPtr token, int tokenInformationClass,
        out uint tokenInformation, uint tokenInformationLength, out uint returnLength);

    [DllImport("advapi32.dll", EntryPoint = "GetTokenInformation", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetTokenInformationBuffer(
        IntPtr token, int tokenInformationClass, IntPtr tokenInformation,
        uint tokenInformationLength, out uint returnLength);

    [DllImport("userenv.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool LoadUserProfile(IntPtr token, ref ProfileInfo profileInfo);

    [DllImport("userenv.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool UnloadUserProfile(IntPtr token, IntPtr profileHandle);

    [DllImport("userenv.dll", EntryPoint = "DeleteProfileW", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DeleteProfile(string sid, string profilePath, string? computerName);

    [DllImport("userenv.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CreateEnvironmentBlock(out IntPtr environment, IntPtr token,
        [MarshalAs(UnmanagedType.Bool)] bool inherit);

    [DllImport("userenv.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DestroyEnvironmentBlock(IntPtr environment);

    [DllImport("userenv.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetUserProfileDirectory(IntPtr token, StringBuilder? profileDirectory, ref uint size);

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CreateProcessAsUser(IntPtr token, string applicationName,
        StringBuilder commandLine, IntPtr processAttributes, IntPtr threadAttributes,
        [MarshalAs(UnmanagedType.Bool)] bool inheritHandles, uint creationFlags,
        IntPtr environment, string currentDirectory, ref StartupInfo startupInfo,
        out ProcessInformation processInformation);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CheckTokenMembership(IntPtr token, IntPtr sid,
        [MarshalAs(UnmanagedType.Bool)] out bool isMember);

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool ConvertStringSidToSid(string stringSid, out IntPtr sid);

    [DllImport("kernel32.dll", EntryPoint = "LocalFree")]
    private static extern IntPtr LocalFree(IntPtr memory);

    [DllImport("kernel32.dll", EntryPoint = "CreateJobObjectW", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern SafeJobHandle CreateJobObject(IntPtr jobAttributes, string? name);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetInformationJobObject(SafeJobHandle job, int informationClass,
        ref JobObjectExtendedLimitInformation information, uint informationLength);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool AssignProcessToJobObject(SafeJobHandle job, IntPtr process);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern uint ResumeThread(IntPtr thread);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool TerminateProcess(IntPtr process, uint exitCode);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetExitCodeProcess(IntPtr process, out uint exitCode);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern uint WaitForSingleObject(IntPtr handle, uint milliseconds);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseHandle(IntPtr handle);
}
) { throw 'Invalid local account SID.' }
            $profile = Get-CimInstance -ClassName Win32_UserProfile -Filter "SID='$sid'"
            if ($null -eq $profile) { exit 0 }
            if ($profile.SID -ne $sid -or $profile.Special -or $profile.Loaded -or [int]$profile.RefCount -gt 0) {
                throw 'The exact customer profile is special, loaded, or still referenced.'
            }
            $actualPath = [IO.Path]::GetFullPath([string]$profile.LocalPath)
            if (-not [string]::Equals($actualPath, $expectedPath, [StringComparison]::OrdinalIgnoreCase)) {
                throw 'The Windows profile path did not match the expected exact path.'
            }
            Remove-CimInstance -InputObject $profile -ErrorAction Stop
            """;
        var powershell = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.Windows),
            "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        if (!File.Exists(powershell))
        {
            failure = "Windows PowerShell is not installed.";
            return false;
        }

        var encoded = Convert.ToBase64String(Encoding.Unicode.GetBytes(script));
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = powershell,
            UseShellExecute = false,
            CreateNoWindow = true,
            ArgumentList = { "-NoLogo", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded }
        });
        if (process is null)
        {
            failure = "Windows could not start the safe CIM cleanup command.";
            return false;
        }

        if (!process.WaitForExit(20_000))
        {
            process.Kill(entireProcessTree: true);
            failure = "Windows timed out while deleting the exact customer profile through CIM.";
            return false;
        }
        failure = process.ExitCode == 0 ? string.Empty : $"CIM cleanup exited with code {process.ExitCode}.";
        return process.ExitCode == 0;
    }

    private static InvalidOperationException NativeFailure(string message) =>
        new($"{message} (Win32 {Marshal.GetLastWin32Error()}).");

    public async ValueTask DisposeAsync()
    {
        try { await EndCurrentSessionAsync(); }
        catch (Exception exception)
        {
            logger.LogError(exception, "The disposable customer session could not be fully removed during Agent shutdown.");
        }
    }

    private static CustomerProfileJournalEntry ToJournalEntry(CustomerProfile profile, string lifecycleState) =>
        new(profile.DeviceId, profile.SessionId, profile.UserName, profile.Sid, profile.LogonSid,
            profile.InteractiveSessionId, profile.ProfilePath, lifecycleState, DateTimeOffset.UtcNow);

    private sealed class CustomerProfile(
        Guid deviceId,
        Guid sessionId,
        string userName,
        string sid,
        string logonSid,
        uint interactiveSessionId,
        IntPtr token,
        IntPtr profileHandle,
        string profilePath)
    {
        public Guid DeviceId { get; } = deviceId;
        public Guid SessionId { get; } = sessionId;
        public string UserName { get; } = userName;
        public string Sid { get; } = sid;
        public string LogonSid { get; } = logonSid;
        public uint InteractiveSessionId { get; } = interactiveSessionId;
        public IntPtr Token { get; } = token;
        public IntPtr ProfileHandle { get; set; } = profileHandle;
        public string ProfilePath { get; } = profilePath;
    }

    private sealed record ActiveGame(Process Process, SafeJobHandle Job);

    [StructLayout(LayoutKind.Sequential)]
    private struct SidAndAttributes
    {
        public IntPtr Sid;
        public uint Attributes;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct TokenGroupsHeader
    {
        public uint GroupCount;
        public SidAndAttributes FirstGroup;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct UserInfo1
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
    private struct ProfileInfo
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

    [StructLayout(LayoutKind.Sequential)]
    private struct StartupInfo
    {
        public int Size;
        public IntPtr Reserved;
        public IntPtr Desktop;
        public IntPtr Title;
        public int X;
        public int Y;
        public int XSize;
        public int YSize;
        public int XCountChars;
        public int YCountChars;
        public int FillAttribute;
        public int Flags;
        public ushort ShowWindow;
        public ushort Reserved2Size;
        public IntPtr Reserved2;
        public IntPtr StandardInput;
        public IntPtr StandardOutput;
        public IntPtr StandardError;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ProcessInformation
    {
        public IntPtr Process;
        public IntPtr Thread;
        public uint ProcessId;
        public uint ThreadId;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JobObjectBasicLimitInformation
    {
        public long PerProcessUserTimeLimit;
        public long PerJobUserTimeLimit;
        public uint LimitFlags;
        public UIntPtr MinimumWorkingSetSize;
        public UIntPtr MaximumWorkingSetSize;
        public uint ActiveProcessLimit;
        public UIntPtr Affinity;
        public uint PriorityClass;
        public uint SchedulingClass;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct IoCounters
    {
        public ulong ReadOperationCount;
        public ulong WriteOperationCount;
        public ulong OtherOperationCount;
        public ulong ReadTransferCount;
        public ulong WriteTransferCount;
        public ulong OtherTransferCount;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JobObjectExtendedLimitInformation
    {
        public JobObjectBasicLimitInformation BasicLimitInformation;
        public IoCounters IoInfo;
        public UIntPtr ProcessMemoryLimit;
        public UIntPtr JobMemoryLimit;
        public UIntPtr PeakProcessMemoryUsed;
        public UIntPtr PeakJobMemoryUsed;
    }

    private sealed class SafeJobHandle() : SafeHandleZeroOrMinusOneIsInvalid(true)
    {
        protected override bool ReleaseHandle() => CloseHandle(handle);
    }

    [DllImport("netapi32.dll", CharSet = CharSet.Unicode)]
    private static extern int NetUserAdd(string? serverName, uint level, IntPtr buffer, out uint parameterError);

    [DllImport("netapi32.dll", CharSet = CharSet.Unicode)]
    private static extern int NetUserDel(string? serverName, string userName);

    [DllImport("netapi32.dll", CharSet = CharSet.Unicode)]
    private static extern int NetUserEnum(
        string? serverName,
        uint level,
        uint filter,
        out IntPtr buffer,
        uint preferredMaximumLength,
        out uint entriesRead,
        out uint totalEntries,
        ref uint resumeHandle);

    [DllImport("netapi32.dll")]
    private static extern int NetApiBufferFree(IntPtr buffer);

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool LogonUser(string userName, string domain, IntPtr password,
        int logonType, int logonProvider, out IntPtr token);

    [DllImport("kernel32.dll")]
    private static extern IntPtr GetCurrentProcess();

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool OpenProcessToken(IntPtr processHandle, uint desiredAccess, out IntPtr tokenHandle);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DuplicateTokenEx(IntPtr existingToken, uint desiredAccess,
        IntPtr tokenAttributes, int impersonationLevel, int tokenType, out IntPtr newToken);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetTokenInformation(IntPtr token, int tokenInformationClass,
        ref uint tokenInformation, uint tokenInformationLength);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetTokenInformation(IntPtr token, int tokenInformationClass,
        out uint tokenInformation, uint tokenInformationLength, out uint returnLength);

    [DllImport("advapi32.dll", EntryPoint = "GetTokenInformation", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetTokenInformationBuffer(
        IntPtr token, int tokenInformationClass, IntPtr tokenInformation,
        uint tokenInformationLength, out uint returnLength);

    [DllImport("userenv.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool LoadUserProfile(IntPtr token, ref ProfileInfo profileInfo);

    [DllImport("userenv.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool UnloadUserProfile(IntPtr token, IntPtr profileHandle);

    [DllImport("userenv.dll", EntryPoint = "DeleteProfileW", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DeleteProfile(string sid, string profilePath, string? computerName);

    [DllImport("userenv.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CreateEnvironmentBlock(out IntPtr environment, IntPtr token,
        [MarshalAs(UnmanagedType.Bool)] bool inherit);

    [DllImport("userenv.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DestroyEnvironmentBlock(IntPtr environment);

    [DllImport("userenv.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetUserProfileDirectory(IntPtr token, StringBuilder? profileDirectory, ref uint size);

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CreateProcessAsUser(IntPtr token, string applicationName,
        StringBuilder commandLine, IntPtr processAttributes, IntPtr threadAttributes,
        [MarshalAs(UnmanagedType.Bool)] bool inheritHandles, uint creationFlags,
        IntPtr environment, string currentDirectory, ref StartupInfo startupInfo,
        out ProcessInformation processInformation);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CheckTokenMembership(IntPtr token, IntPtr sid,
        [MarshalAs(UnmanagedType.Bool)] out bool isMember);

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool ConvertStringSidToSid(string stringSid, out IntPtr sid);

    [DllImport("kernel32.dll", EntryPoint = "LocalFree")]
    private static extern IntPtr LocalFree(IntPtr memory);

    [DllImport("kernel32.dll", EntryPoint = "CreateJobObjectW", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern SafeJobHandle CreateJobObject(IntPtr jobAttributes, string? name);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetInformationJobObject(SafeJobHandle job, int informationClass,
        ref JobObjectExtendedLimitInformation information, uint informationLength);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool AssignProcessToJobObject(SafeJobHandle job, IntPtr process);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern uint ResumeThread(IntPtr thread);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool TerminateProcess(IntPtr process, uint exitCode);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetExitCodeProcess(IntPtr process, out uint exitCode);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern uint WaitForSingleObject(IntPtr handle, uint milliseconds);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseHandle(IntPtr handle);
}
