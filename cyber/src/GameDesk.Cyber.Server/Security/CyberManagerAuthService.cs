using System.Security.Cryptography;
using System.Text;
using GameDesk.Cyber.Domain.Security;
using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Security;

public enum BootstrapResult { Created, SecretNotConfigured, InvalidSecret, InvalidRequest, AlreadyBootstrapped }

public sealed record LoginResult(
    string AccessToken,
    DateTimeOffset ExpiresAtUtc,
    Guid UserId,
    string DisplayName,
    string Role);

public sealed class CyberManagerAuthService(
    CyberDbContext database,
    IConfiguration configuration,
    TimeProvider timeProvider)
{
    private static readonly TimeSpan TokenLifetime = TimeSpan.FromHours(8);

    public async Task<BootstrapResult> BootstrapAsync(
        string? bootstrapSecret,
        string? userName,
        string? displayName,
        string? password,
        CancellationToken cancellationToken)
    {
        var expectedSecret = configuration["Cyber:BootstrapSecret"];
        if (string.IsNullOrWhiteSpace(expectedSecret) || expectedSecret.Length < 32)
            return BootstrapResult.SecretNotConfigured;

        if (string.IsNullOrWhiteSpace(bootstrapSecret) ||
            !FixedTimeTextEquals(bootstrapSecret, expectedSecret))
            return BootstrapResult.InvalidSecret;

        var normalizedUserName = NormalizeUserName(userName);
        if (normalizedUserName is null ||
            string.IsNullOrWhiteSpace(displayName) ||
            displayName.Trim().Length > 120 ||
            string.IsNullOrEmpty(password) ||
            password.Length < 12 ||
            password.Length > 256)
            return BootstrapResult.InvalidRequest;

        await using var transaction = await database.Database.BeginTransactionAsync(cancellationToken);
        if (await database.Users.AnyAsync(cancellationToken))
            return BootstrapResult.AlreadyBootstrapped;

        var now = timeProvider.GetUtcNow();
        var owner = new CyberUser
        {
            UserName = userName!.Trim(),
            NormalizedUserName = normalizedUserName,
            DisplayName = displayName.Trim(),
            PasswordVerifier = PasswordCredentials.Hash(password),
            Role = CyberUserRole.Owner,
            IsEnabled = true,
            CreatedAtUtc = now
        };
        database.Users.Add(owner);
        database.AuditEntries.Add(new CyberAuditEntry
        {
            ActorUserId = owner.Id,
            ActorDisplayNameSnapshot = owner.DisplayName,
            Action = "user.bootstrap-created",
            TargetType = "user",
            TargetId = owner.Id.ToString("D"),
            DetailsJson = "{\"role\":\"Owner\",\"isEnabled\":true}",
            OccurredAtUtc = now,
            OccurredAtUtcUnixMilliseconds = now.ToUnixTimeMilliseconds()
        });

        try
        {
            await database.SaveChangesAsync(cancellationToken);
            await transaction.CommitAsync(cancellationToken);
            return BootstrapResult.Created;
        }
        catch (DbUpdateException)
        {
            await transaction.RollbackAsync(cancellationToken);
            return BootstrapResult.AlreadyBootstrapped;
        }
    }

    public async Task<LoginResult?> LoginAsync(
        string? userName,
        string? password,
        CancellationToken cancellationToken)
    {
        var normalizedUserName = NormalizeUserName(userName);
        if (normalizedUserName is null || string.IsNullOrEmpty(password))
            return null;

        var user = await database.Users.SingleOrDefaultAsync(
            x => x.NormalizedUserName == normalizedUserName, cancellationToken);

        if (user is null || !user.IsEnabled ||
            !PasswordCredentials.Verify(password, user.PasswordVerifier))
            return null;

        var rawToken = CyberTokenHash.CreateToken();
        var now = timeProvider.GetUtcNow();
        var expiresAt = now.Add(TokenLifetime);

        database.ManagerTokens.Add(new CyberManagerToken
        {
            UserId = user.Id,
            TokenHash = CyberTokenHash.Hash(rawToken),
            CreatedAtUtc = now,
            ExpiresAtUtc = expiresAt
        });
        user.LastLoginAtUtc = now;

        await database.SaveChangesAsync(cancellationToken);
        return new LoginResult(rawToken, expiresAt, user.Id, user.DisplayName, user.Role.ToString());
    }

    public async Task RevokeTokenAsync(Guid userId, Guid tokenId, CancellationToken cancellationToken)
    {
        var token = await database.ManagerTokens.SingleOrDefaultAsync(
            x => x.Id == tokenId && x.UserId == userId, cancellationToken);

        if (token is null || token.RevokedAtUtc is not null)
            return;

        token.RevokedAtUtc = timeProvider.GetUtcNow();
        await database.SaveChangesAsync(cancellationToken);
    }

    public static string? NormalizeUserName(string? userName)
    {
        if (string.IsNullOrWhiteSpace(userName))
            return null;

        var value = userName.Trim();
        if (value.Length is < 3 or > 40 ||
            value.Any(c => !(char.IsLetterOrDigit(c) || c is '_' or '-' or '.')))
            return null;

        return value.ToUpperInvariant();
    }

    private static bool FixedTimeTextEquals(string left, string right)
    {
        var leftHash = SHA256.HashData(Encoding.UTF8.GetBytes(left));
        var rightHash = SHA256.HashData(Encoding.UTF8.GetBytes(right));
        return CryptographicOperations.FixedTimeEquals(leftHash, rightHash);
    }
}