using System.Security.Cryptography;
using System.Text.Json;
using GameDesk.Cyber.Agent.Models;

namespace GameDesk.Cyber.Agent.Services;

/// <summary>
/// Persists the PC credential under the Windows service account's profile.
/// DPAPI CurrentUser means a different local user cannot decrypt the file.
/// </summary>
public sealed class AgentIdentityStore
{
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);

    private static string IdentityPath
    {
        get
        {
            var root = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            if (string.IsNullOrWhiteSpace(root))
                throw new InvalidOperationException("The Windows service profile is unavailable.");
            return Path.Combine(root, "GameDesk", "Cyber", "Agent", "identity.bin");
        }
    }

    public AgentIdentity? Load()
    {
        if (!File.Exists(IdentityPath))
            return null;

        try
        {
            var protectedBytes = File.ReadAllBytes(IdentityPath);
            var clearBytes = ProtectedData.Unprotect(
                protectedBytes,
                "GameDeskCyberAgentIdentityV1"u8.ToArray(),
                DataProtectionScope.CurrentUser);
            try
            {
                return JsonSerializer.Deserialize<AgentIdentity>(clearBytes, JsonOptions);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(clearBytes);
            }
        }
        catch (CryptographicException)
        {
            throw new InvalidOperationException(
                "The stored device identity cannot be decrypted under this Windows service account.");
        }
        catch (JsonException)
        {
            throw new InvalidOperationException("The stored device identity is corrupted.");
        }
    }

    public void Save(AgentIdentity identity)
    {
        ArgumentNullException.ThrowIfNull(identity);

        var clearBytes = JsonSerializer.SerializeToUtf8Bytes(identity, JsonOptions);
        try
        {
            var protectedBytes = ProtectedData.Protect(
                clearBytes,
                "GameDeskCyberAgentIdentityV1"u8.ToArray(),
                DataProtectionScope.CurrentUser);

            var directory = Path.GetDirectoryName(IdentityPath)!;
            Directory.CreateDirectory(directory);
            var temporaryPath = IdentityPath + ".tmp";
            File.WriteAllBytes(temporaryPath, protectedBytes);
            File.Move(temporaryPath, IdentityPath, overwrite: true);
            CryptographicOperations.ZeroMemory(protectedBytes);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(clearBytes);
        }
    }

    public Guid GetOrCreateInstallId()
    {
        var idPath = Path.ChangeExtension(IdentityPath, ".install-id");
        var directory = Path.GetDirectoryName(idPath)!;
        Directory.CreateDirectory(directory);

        if (File.Exists(idPath) && Guid.TryParse(File.ReadAllText(idPath).Trim(), out var existing))
            return existing;

        var created = Guid.NewGuid();
        File.WriteAllText(idPath, created.ToString("D"));
        return created;
    }
}