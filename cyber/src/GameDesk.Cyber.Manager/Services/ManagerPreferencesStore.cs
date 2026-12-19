using System.IO;
using System.Text.Json;

namespace GameDesk.Cyber.Manager.Services;

public sealed class ManagerPreferencesStore
{
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);

    private static string PreferencesPath
    {
        get
        {
            var root = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            return Path.Combine(root, "GameDesk", "Cyber", "manager-preferences.json");
        }
    }

    public int LoadExpiryAlertLeadMinutes()
    {
        try
        {
            if (!File.Exists(PreferencesPath))
                return 5;

            var preferences = JsonSerializer.Deserialize<ManagerPreferences>(
                File.ReadAllText(PreferencesPath), JsonOptions);
            return preferences?.ExpiryAlertLeadMinutes is >= 0 and <= 60
                ? preferences.ExpiryAlertLeadMinutes
                : 5;
        }
        catch (IOException)
        {
            return 5;
        }
        catch (JsonException)
        {
            return 5;
        }
    }

    public IReadOnlyDictionary<Guid, long> LoadAlertedSessionSchedules()
    {
        try
        {
            if (!File.Exists(PreferencesPath))
                return new Dictionary<Guid, long>();
            var preferences = JsonSerializer.Deserialize<ManagerPreferences>(
                File.ReadAllText(PreferencesPath), JsonOptions);
            return preferences?.AlertedSessionSchedules ?? new Dictionary<Guid, long>();
        }
        catch (IOException) { return new Dictionary<Guid, long>(); }
        catch (JsonException) { return new Dictionary<Guid, long>(); }
    }

    public void SaveAlertedSessionSchedule(Guid sessionId, long scheduleMilliseconds)
    {
        var preferences = LoadPreferences();
        preferences.AlertedSessionSchedules[sessionId] = scheduleMilliseconds;
        Save(preferences);
    }

    public void RemoveAlertedSessionSchedule(Guid sessionId)
    {
        var preferences = LoadPreferences();
        if (preferences.AlertedSessionSchedules.Remove(sessionId))
            Save(preferences);
    }

    public void RetainAlertedSessions(IReadOnlySet<Guid> activeSessionIds)
    {
        var preferences = LoadPreferences();
        var removed = preferences.AlertedSessionSchedules.Keys
            .Where(id => !activeSessionIds.Contains(id)).ToArray();
        foreach (var id in removed)
            preferences.AlertedSessionSchedules.Remove(id);
        if (removed.Length > 0)
            Save(preferences);
    }

    public void SaveExpiryAlertLeadMinutes(int minutes)
    {
        if (minutes is < 0 or > 60)
            throw new ArgumentOutOfRangeException(nameof(minutes));

        var preferences = LoadPreferences();
        preferences.ExpiryAlertLeadMinutes = minutes;
        Save(preferences);
    }

    private static ManagerPreferences LoadPreferences()
    {
        try
        {
            if (File.Exists(PreferencesPath))
                return JsonSerializer.Deserialize<ManagerPreferences>(
                    File.ReadAllText(PreferencesPath), JsonOptions) ?? new ManagerPreferences();
        }
        catch (IOException) { }
        catch (JsonException) { }
        return new ManagerPreferences();
    }

    private static void Save(ManagerPreferences preferences)
    {
        var directory = Path.GetDirectoryName(PreferencesPath)!;
        Directory.CreateDirectory(directory);
        var temporaryPath = PreferencesPath + ".tmp";
        File.WriteAllText(temporaryPath, JsonSerializer.Serialize(preferences, JsonOptions));
        File.Move(temporaryPath, PreferencesPath, overwrite: true);
    }

    private sealed class ManagerPreferences
    {
        public ManagerPreferences() { }

        public int ExpiryAlertLeadMinutes { get; set; } = 5;
        public Dictionary<Guid, long> AlertedSessionSchedules { get; set; } = [];
    }
}
