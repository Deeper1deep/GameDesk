using System.Security.Cryptography;

namespace GameDesk.Cyber.Domain.Security;

public static class PasswordCredentials
{
    public const int CurrentIterations = 310_000;
    private const int SaltBytes = 16;
    private const int HashBytes = 32;
    private const string Algorithm = "pbkdf2-sha256";

    public static string Hash(string password)
    {
        ArgumentException.ThrowIfNullOrEmpty(password);
        var salt = RandomNumberGenerator.GetBytes(SaltBytes);
        var hash = Rfc2898DeriveBytes.Pbkdf2(password, salt, CurrentIterations, HashAlgorithmName.SHA256, HashBytes);
        return $"v1${Algorithm}${CurrentIterations}${Convert.ToBase64String(salt)}${Convert.ToBase64String(hash)}";
    }

    public static bool Verify(string password, string encodedVerifier)
    {
        if (string.IsNullOrEmpty(password) || string.IsNullOrWhiteSpace(encodedVerifier))
            return false;

        var parts = encodedVerifier.Split('$');
        if (parts.Length != 5 || parts[0] != "v1" || parts[1] != Algorithm ||
            !int.TryParse(parts[2], out var iterations) || iterations is < 100_000 or > 2_000_000)
            return false;

        try
        {
            var salt = Convert.FromBase64String(parts[3]);
            var expected = Convert.FromBase64String(parts[4]);
            if (salt.Length is < 16 or > 64 || expected.Length != HashBytes)
                return false;

            var actual = Rfc2898DeriveBytes.Pbkdf2(password, salt, iterations, HashAlgorithmName.SHA256, HashBytes);
            return CryptographicOperations.FixedTimeEquals(actual, expected);
        }
        catch (FormatException) { return false; }
        catch (CryptographicException) { return false; }
    }
}