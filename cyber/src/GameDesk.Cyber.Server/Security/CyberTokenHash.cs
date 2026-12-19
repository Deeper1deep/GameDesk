using System.Security.Cryptography;
using System.Text;

namespace GameDesk.Cyber.Server.Security;

public static class CyberTokenHash
{
    public static string CreateToken() =>
        Convert.ToHexString(RandomNumberGenerator.GetBytes(32)).ToLowerInvariant();

    public static string Hash(string token) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(token))).ToLowerInvariant();
}