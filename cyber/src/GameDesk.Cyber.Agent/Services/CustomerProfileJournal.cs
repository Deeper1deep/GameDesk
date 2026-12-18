using System.Diagnostics;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace GameDesk.Cyber.Agent.Services;

public sealed record CustomerProfileJournalEntry(
    Guid DeviceId,
    Guid SessionId,
    string AccountName,
    string? Sid,
    string? LogonSid,
    uint? InteractiveSessionId,
    string? ProfilePath,
    string LifecycleState,
    DateTimeOffset UpdatedAtUtc);

/// <summary>
/// Durable, ACL-protected ownership journal for temporary customer Windows accounts.
/// It stores lifecycle identifiers only; never passwords, tokens, or customer content.
/// </summary>
public sealed class CustomerProfileJournal
{
    private const int CurrentSchemaVersion = 1;
    private const long MaximumJournalBytes = 4 * 1024 * 1024;
    private static readonly object ProcessGate = new();
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web)
    {
        PropertyNameCaseInsensitive = true,
        WriteIndented = true
    };

    private readonly string directoryPath;
    private readonly string journalPath;
    private bool storageSecured;

    public CustomerProfileJournal(string? directoryPath = null)
    {
        if (string.IsNullOrWhiteSpace(directoryPath))
        {
            var commonData = Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData);
            if (string.IsNullOrWhiteSpace(commonData))
                throw new InvalidOperationException("Windows did not provide the common application-data directory.");
            directoryPath = Path.Combine(commonData, "GameDesk", "Cyber", "Agent", "CustomerProfiles");
        }

        if (!Path.IsPathFullyQualified(directoryPath))
            throw new ArgumentException("The customer profile journal directory must be absolute.", nameof(directoryPath));

        this.directoryPath = Path.GetFullPath(directoryPath);
        journalPath = Path.Combine(this.directoryPath, "customer-profiles.json");
    }

    public IReadOnlyList<CustomerProfileJournalEntry> ReadAll()
    {
        EnsureWindows();
        lock (ProcessGate)
        {
            EnsureSecureStorage();
            return ReadEntriesWithoutLock();
        }
    }

    public void Upsert(CustomerProfileJournalEntry entry)
    {
        EnsureWindows();
        Validate(entry);
        lock (ProcessGate)
        {
            EnsureSecureStorage();
            var entries = ReadEntriesWithoutLock();
            var existing = entries.FindIndex(x =>
                x.SessionId == entry.SessionId ||
                string.Equals(x.AccountName, entry.AccountName, StringComparison.OrdinalIgnoreCase));
            if (existing >= 0)
            {
                var previous = entries[existing];
                if (previous.SessionId != entry.SessionId ||
                    previous.DeviceId != entry.DeviceId ||
                    !string.Equals(previous.AccountName, entry.AccountName, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidDataException("A customer profile journal identity cannot be reassigned.");
                entries[existing] = entry with { UpdatedAtUtc = DateTimeOffset.UtcNow };
            }
            else
            {
                entries.Add(entry with { UpdatedAtUtc = DateTimeOffset.UtcNow });
            }
            WriteEntriesWithoutLock(entries);
        }
    }

    public void Remove(Guid deviceId, Guid sessionId)
    {
        EnsureWindows();
        if (deviceId == Guid.Empty || sessionId == Guid.Empty)
            throw new ArgumentException("Valid device and session IDs are required.");

        lock (ProcessGate)
        {
            EnsureSecureStorage();
            var entries = ReadEntriesWithoutLock();
            var index = entries.FindIndex(x => x.DeviceId == deviceId && x.SessionId == sessionId);
            if (index < 0)
                return;
            entries.RemoveAt(index);
            WriteEntriesWithoutLock(entries);
        }
    }

    private List<CustomerProfileJournalEntry> ReadEntriesWithoutLock()
    {
        if (!File.Exists(journalPath))
            return [];

        var attributes = File.GetAttributes(journalPath);
        if ((attributes & (FileAttributes.ReparsePoint | FileAttributes.Directory)) != 0)
            throw new InvalidDataException("The customer profile journal is not a regular file.");

        var info = new FileInfo(journalPath);
        if (info.Length is <= 0 or > MaximumJournalBytes)
            throw new InvalidDataException("The customer profile journal has an invalid size.");

        JournalDocument? document;
        try
        {
            document = JsonSerializer.Deserialize<JournalDocument>(File.ReadAllBytes(journalPath), JsonOptions);
        }
        catch (JsonException exception)
        {
            throw new InvalidDataException("The customer profile journal is corrupt; cleanup is blocked until repair.", exception);
        }

        if (document is null ||
            document.SchemaVersion != CurrentSchemaVersion ||
            document.Entries is null ||
            document.Entries.Count > 4096)
            throw new InvalidDataException("The customer profile journal has an unsupported schema or entry count.");

        var entries = document.Entries.ToList();
        var names = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var sessions = new HashSet<Guid>();
        foreach (var entry in entries)
        {
            Validate(entry);
            if (!names.Add(entry.AccountName) || !sessions.Add(entry.SessionId))
                throw new InvalidDataException("The journal contains duplicate account or session identities.");
        }
        return entries;
    }

    private void WriteEntriesWithoutLock(List<CustomerProfileJournalEntry> entries)
    {
        var bytes = JsonSerializer.SerializeToUtf8Bytes(
            new JournalDocument(CurrentSchemaVersion, entries),
            JsonOptions);
        if (bytes.Length > MaximumJournalBytes)
            throw new InvalidDataException("The customer profile journal exceeded its maximum size.");

        var temporaryPath = Path.Combine(
            directoryPath,
            "customer-profiles-" + Guid.NewGuid().ToString("N") + ".tmp");
        try
        {
            using (var stream = new FileStream(
                       temporaryPath,
                       FileMode.CreateNew,
                       FileAccess.Write,
                       FileShare.None,
                       bufferSize: 4096,
                       options: FileOptions.WriteThrough))
            {
                stream.Write(bytes);
                stream.Flush(flushToDisk: true);
            }

            if (File.Exists(journalPath))
                File.Replace(temporaryPath, journalPath, destinationBackupFileName: null, ignoreMetadataErrors: true);
            else
                File.Move(temporaryPath, journalPath);

            SecureJournalFile();
        }
        finally
        {
            try { File.Delete(temporaryPath); }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }

    private void EnsureSecureStorage()
    {
        if (storageSecured)
            return;

        Directory.CreateDirectory(directoryPath);
        if ((File.GetAttributes(directoryPath) & FileAttributes.ReparsePoint) != 0)
            throw new InvalidDataException("The journal directory cannot be a reparse point.");

        // icacls command forms are separate: /setowner cannot be combined with
        // DACL operations in the same invocation (it returns ERROR_INVALID_PARAMETER).
        RunIcacls(directoryPath, "/setowner", "*S-1-5-18");
        RunIcacls(directoryPath, "/inheritancelevel:r");
        RunIcacls(directoryPath,
            "/grant:r",
            "*S-1-5-18:(OI)(CI)F",
            "*S-1-5-32-544:(OI)(CI)F");

        if (File.Exists(journalPath))
            SecureJournalFile();

        storageSecured = true;
    }

    private void SecureJournalFile()
    {
        if (!File.Exists(journalPath))
            return;
        if ((File.GetAttributes(journalPath) & FileAttributes.ReparsePoint) != 0)
            throw new InvalidDataException("The journal file cannot be a reparse point.");

        RunIcacls(journalPath, "/setowner", "*S-1-5-18");
        RunIcacls(journalPath, "/inheritancelevel:r");
        RunIcacls(journalPath,
            "/grant:r",
            "*S-1-5-18:F",
            "*S-1-5-32-544:F");
    }

    private static void RunIcacls(string path, params string[] arguments)
    {
        var executable = Path.Combine(Environment.SystemDirectory, "icacls.exe");
        if (!File.Exists(executable))
            throw new PlatformNotSupportedException("Windows icacls.exe is required to secure the profile journal.");

        var startInfo = new ProcessStartInfo
        {
            FileName = executable,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };
        startInfo.ArgumentList.Add(path);
        foreach (var argument in arguments)
            startInfo.ArgumentList.Add(argument);

        using var process = Process.Start(startInfo)
            ?? throw new IOException("Windows could not start icacls to secure the journal.");
        var standardOutput = process.StandardOutput.ReadToEndAsync();
        var standardError = process.StandardError.ReadToEndAsync();
        if (!process.WaitForExit(15_000))
        {
            process.Kill(entireProcessTree: true);
            throw new TimeoutException("Timed out while securing the customer profile journal.");
        }

        Task.WaitAll(standardOutput, standardError);
        if (process.ExitCode != 0)
        {
            var diagnostic = string.Join(" ", new[] { standardOutput.Result, standardError.Result }
                .Where(value => !string.IsNullOrWhiteSpace(value))
                .Select(value => value.Trim()));
            throw new UnauthorizedAccessException(
                $"Could not apply the profile journal ACL (icacls exit {process.ExitCode}): {diagnostic}");
        }
    }

    private static void Validate(CustomerProfileJournalEntry entry)
    {
        ArgumentNullException.ThrowIfNull(entry);
        if (entry.DeviceId == Guid.Empty || entry.SessionId == Guid.Empty)
            throw new InvalidDataException("A journal entry must contain valid device and session IDs.");
        if (!Regex.IsMatch(entry.AccountName ?? string.Empty, @"^GDC_[A-Fa-f0-9]{12}$", RegexOptions.CultureInvariant))
            throw new InvalidDataException("A journal entry contains an invalid temporary account name.");
        if (entry.Sid is not null &&
            !Regex.IsMatch(entry.Sid, @"^S-1-5-21-(\d+-){2}\d+-\d+$", RegexOptions.CultureInvariant))
            throw new InvalidDataException("A journal entry contains an invalid local account SID.");
        if (entry.LogonSid is not null &&
            !Regex.IsMatch(entry.LogonSid, @"^S-1-5-5-\d+-\d+$", RegexOptions.CultureInvariant))
            throw new InvalidDataException("A journal entry contains an invalid logon SID.");
        if (entry.InteractiveSessionId == uint.MaxValue)
            throw new InvalidDataException("A journal entry contains an invalid interactive session ID.");
        if (entry.ProfilePath is not null && !Path.IsPathFullyQualified(entry.ProfilePath))
            throw new InvalidDataException("A journal entry contains a non-absolute profile path.");
        if (entry.LifecycleState is not (
            "Provisioning" or "AccountCreated" or "ProfileLoaded" or "Active" or
            "CleanupPending" or "ProfileUnloaded" or "ProfileDeleted" or "RecoveryPending"))
            throw new InvalidDataException("A journal entry contains an unknown lifecycle state.");
    }

    private static void EnsureWindows()
    {
        if (!OperatingSystem.IsWindows())
            throw new PlatformNotSupportedException("The customer profile journal is available only on Windows.");
    }

    private sealed record JournalDocument(int SchemaVersion, List<CustomerProfileJournalEntry> Entries);
}
