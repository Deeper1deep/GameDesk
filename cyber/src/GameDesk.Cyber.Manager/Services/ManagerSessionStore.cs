using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace GameDesk.Cyber.Manager.Services;

public sealed record PersistedManagerSession(
    string ServerUrl,
    string AccessToken,
    DateTimeOffset ExpiresAtUtc,
    string DisplayName,
    string Role);

public sealed class ManagerSessionStore
{
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);

    private static string SessionPath
    {
        get
        {
            var root = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            return Path.Combine(root, "GameDesk", "Cyber", "manager-session.bin");
        }
    }

    public void Save(PersistedManagerSession session)
    {
        var json = JsonSerializer.SerializeToUtf8Bytes(session, JsonOptions);
        var protectedBytes = ProtectedData.Protect(json, null, DataProtectionScope.CurrentUser);
        var directory = Path.GetDirectoryName(SessionPath)!;
        Directory.CreateDirectory(directory);
        var temporaryPath = SessionPath + ".tmp";
        File.WriteAllBytes(temporaryPath, protectedBytes);
        File.Move(temporaryPath, SessionPath, overwrite: true);
        CryptographicOperations.ZeroMemory(json);
    }

    public PersistedManagerSession? Load()
    {
        if (!File.Exists(SessionPath))
            return null;

        try
        {
            var protectedBytes = File.ReadAllBytes(SessionPath);
            var json = ProtectedData.Unprotect(protectedBytes, null, DataProtectionScope.CurrentUser);
            try
            {
                return JsonSerializer.Deserialize<PersistedManagerSession>(json, JsonOptions);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(json);
            }
        }
        catch (CryptographicException)
        {
            Clear();
            return null;
        }
        catch (JsonException)
        {
            Clear();
            return null;
        }
        catch (IOException)
        {
            return null;
        }
    }

    public void Clear()
    {
        try
        {
            if (File.Exists(SessionPath))
                File.Delete(SessionPath);
        }
        catch (IOException)
        {
            // A failed local cleanup is non-fatal; expired tokens are still rejected server-side.
        }
    }
}