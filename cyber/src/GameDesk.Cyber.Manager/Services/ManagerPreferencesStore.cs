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

    public void SaveExpiryAlertLeadMinutes(int minutes)
    {
        if (minutes is < 0 or > 60)
            throw new ArgumentOutOfRangeException(nameof(minutes));

        var directory = Path.GetDirectoryName(PreferencesPath)!;
        Directory.CreateDirectory(directory);
        var temporaryPath = PreferencesPath + ".tmp";
        File.WriteAllText(temporaryPath, JsonSerializer.Serialize(
            new ManagerPreferences(minutes), JsonOptions));
        File.Move(temporaryPath, PreferencesPath, overwrite: true);
    }

    private sealed record ManagerPreferences(int ExpiryAlertLeadMinutes);
}
