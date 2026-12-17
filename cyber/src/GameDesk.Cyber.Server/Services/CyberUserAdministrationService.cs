using System.Text.Json;
using GameDesk.Cyber.Domain.Security;
using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using GameDesk.Cyber.Server.Security;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Services;

public enum UserAdministrationError
{
    UserNotFound,
    UserNameAlreadyExists,
    Forbidden,
    InvalidRequest,
    LastEnabledOwner,
    SelfRoleChangeNotAllowed
}

public sealed class UserAdministrationException(
    UserAdministrationError error, string message) : Exception(message)
{
    public UserAdministrationError Error { get; } = error;
}

public sealed record CyberManagedUserView(
    Guid Id,
    string UserName,
    string DisplayName,
    string Role,
    bool IsEnabled,
    DateTimeOffset CreatedAtUtc,
    DateTimeOffset? LastLoginAtUtc);

public sealed record CyberAuditEntryView(
    Guid Id,
    string ActorDisplayName,
    Guid ActorUserId,
    string Action,
    string TargetType,
    string TargetId,
    string DetailsJson,
    DateTimeOffset OccurredAtUtc);

public sealed class CyberUserAdministrationService(
    CyberDbContext database,
    TimeProvider timeProvider)
{
    public async Task<IReadOnlyList<CyberManagedUserView>> GetUsersAsync(
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        var actor = await GetEnabledActorAsync(actorUserId, cancellationToken);
        var query = database.Users.AsNoTracking();
        if (actor.Role == CyberUserRole.Manager)
            query = query.Where(x => x.Role == CyberUserRole.Cashier);

        return await query
            .OrderBy(x => x.Role)
            .ThenBy(x => x.DisplayName)
            .Select(x => new CyberManagedUserView(
                x.Id, x.UserName, x.DisplayName, x.Role.ToString(), x.IsEnabled,
                x.CreatedAtUtc, x.LastLoginAtUtc))
            .ToListAsync(cancellationToken);
    }

    public async Task<IReadOnlyList<CyberAuditEntryView>> GetAuditAsync(
        int take,
        CancellationToken cancellationToken)
    {
        var boundedTake = Math.Clamp(take, 1, 250);
        return await database.AuditEntries.AsNoTracking()
            .OrderByDescending(x => x.OccurredAtUtcUnixMilliseconds)
            .Take(boundedTake)
            .Select(x => new CyberAuditEntryView(
                x.Id, x.ActorDisplayNameSnapshot, x.ActorUserId, x.Action,
                x.TargetType, x.TargetId, x.DetailsJson, x.OccurredAtUtc))
            .ToListAsync(cancellationToken);
    }

    public async Task<CyberManagedUserView> CreateUserAsync(
        string? userName,
        string? displayName,
        string? password,
        string? role,
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        var actor = await GetEnabledActorAsync(actorUserId, cancellationToken);
        var normalized = CyberManagerAuthService.NormalizeUserName(userName);
        var cleanDisplayName = displayName?.Trim() ?? string.Empty;
        if (normalized is null || cleanDisplayName.Length is < 2 or > 120 ||
            string.IsNullOrEmpty(password) || password.Length is < 12 or > 256 ||
            !Enum.TryParse<CyberUserRole>(role, true, out var parsedRole) ||
            parsedRole == CyberUserRole.Owner)
            throw Invalid("User details are invalid. Passwords must contain at least 12 characters.");

        EnsureCanManageRole(actor, parsedRole);

        if (await database.Users.AnyAsync(x => x.NormalizedUserName == normalized, cancellationToken))
            throw new UserAdministrationException(
                UserAdministrationError.UserNameAlreadyExists, "A user with this username already exists.");

        var now = timeProvider.GetUtcNow();
        var user = new CyberUser
        {
            UserName = userName!.Trim(),
            NormalizedUserName = normalized,
            DisplayName = cleanDisplayName,
            PasswordVerifier = PasswordCredentials.Hash(password),
            Role = parsedRole,
            IsEnabled = true,
            CreatedAtUtc = now
        };

        database.Users.Add(user);
        WriteAudit(actor, "user.created", "user", user.Id.ToString("D"), new
        {
            userName = user.UserName,
            displayName = user.DisplayName,
            role = user.Role.ToString(),
            isEnabled = true
        }, now);

        try
        {
            await database.SaveChangesAsync(cancellationToken);
        }
        catch (DbUpdateException)
        {
            throw new UserAdministrationException(
                UserAdministrationError.UserNameAlreadyExists,
                "A user with this username already exists.");
        }

        return ToView(user);
    }

    public async Task<CyberManagedUserView> UpdateUserAsync(
        Guid targetUserId,
        string? displayName,
        string? role,
        bool isEnabled,
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        var actor = await GetEnabledActorAsync(actorUserId, cancellationToken);
        var target = await database.Users.SingleOrDefaultAsync(
            x => x.Id == targetUserId, cancellationToken);
        if (target is null)
            throw new UserAdministrationException(UserAdministrationError.UserNotFound, "User was not found.");

        if (!Enum.TryParse<CyberUserRole>(role, true, out var parsedRole))
            throw Invalid("The selected role is invalid.");

        var cleanDisplayName = displayName?.Trim() ?? string.Empty;
        if (cleanDisplayName.Length is < 2 or > 120)
            throw Invalid("Display name must contain between 2 and 120 characters.");

        EnsureCanManageTarget(actor, target, parsedRole, isEnabled);

        if (target.Role == CyberUserRole.Owner &&
            (parsedRole != CyberUserRole.Owner || !isEnabled))
        {
            var enabledOwners = await database.Users.CountAsync(
                x => x.Role == CyberUserRole.Owner && x.IsEnabled, cancellationToken);
            if (enabledOwners <= 1)
                throw new UserAdministrationException(
                    UserAdministrationError.LastEnabledOwner,
                    "The shop must retain at least one enabled owner account.");
        }

        if (target.Id == actor.Id &&
            (target.Role != parsedRole || target.IsEnabled != isEnabled))
            throw new UserAdministrationException(
                UserAdministrationError.SelfRoleChangeNotAllowed,
                "You cannot disable your own account or change your own role.");

        var previousDisplayName = target.DisplayName;
        var previousRole = target.Role;
        var previousEnabled = target.IsEnabled;
        target.DisplayName = cleanDisplayName;
        target.Role = parsedRole;
        target.IsEnabled = isEnabled;

        var permissionsChanged = previousRole != parsedRole || previousEnabled != isEnabled;
        var now = timeProvider.GetUtcNow();
        if (permissionsChanged)
        {
            var activeTokens = await database.ManagerTokens
                .Where(x => x.UserId == target.Id && x.RevokedAtUtc == null)
                .ToListAsync(cancellationToken);
            foreach (var token in activeTokens)
                token.RevokedAtUtc = now;
        }

        WriteAudit(actor, "user.updated", "user", target.Id.ToString("D"), new
        {
            previousDisplayName,
            displayName = target.DisplayName,
            previousRole = previousRole.ToString(),
            role = target.Role.ToString(),
            previousIsEnabled = previousEnabled,
            isEnabled = target.IsEnabled,
            activeTokensRevoked = permissionsChanged
        }, now);

        await database.SaveChangesAsync(cancellationToken);
        return ToView(target);
    }

    public async Task ResetPasswordAsync(
        Guid targetUserId,
        string? newPassword,
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        var actor = await GetEnabledActorAsync(actorUserId, cancellationToken);
        var target = await database.Users.SingleOrDefaultAsync(
            x => x.Id == targetUserId, cancellationToken);
        if (target is null)
            throw new UserAdministrationException(UserAdministrationError.UserNotFound, "User was not found.");

        if (string.IsNullOrEmpty(newPassword) || newPassword.Length is < 12 or > 256)
            throw Invalid("Passwords must contain between 12 and 256 characters.");

        EnsureCanManageTarget(actor, target, target.Role, target.IsEnabled);
        if (target.Id == actor.Id)
            throw new UserAdministrationException(
                UserAdministrationError.Forbidden,
                "You cannot reset your own password from user management. Sign out and use the account recovery process.");

        var now = timeProvider.GetUtcNow();
        target.PasswordVerifier = PasswordCredentials.Hash(newPassword);
        var tokens = await database.ManagerTokens
            .Where(x => x.UserId == target.Id && x.RevokedAtUtc == null)
            .ToListAsync(cancellationToken);
        foreach (var token in tokens)
            token.RevokedAtUtc = now;

        WriteAudit(actor, "user.password-reset", "user", target.Id.ToString("D"), new
        {
            credentialsChanged = true,
            activeTokensRevoked = tokens.Count
        }, now);

        await database.SaveChangesAsync(cancellationToken);
    }

    private async Task<CyberUser> GetEnabledActorAsync(
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        if (actorUserId == Guid.Empty)
            throw new UserAdministrationException(UserAdministrationError.Forbidden, "An authenticated shop user is required.");

        var actor = await database.Users.SingleOrDefaultAsync(
            x => x.Id == actorUserId && x.IsEnabled, cancellationToken);
        if (actor is null)
            throw new UserAdministrationException(UserAdministrationError.Forbidden, "The acting user is unavailable.");
        if (actor.Role is not (CyberUserRole.Owner or CyberUserRole.Manager))
            throw new UserAdministrationException(UserAdministrationError.Forbidden, "Manager permissions are required.");
        return actor;
    }

    private static void EnsureCanManageRole(CyberUser actor, CyberUserRole requestedRole)
    {
        if (requestedRole == CyberUserRole.Owner ||
            actor.Role == CyberUserRole.Manager && requestedRole != CyberUserRole.Cashier)
            throw new UserAdministrationException(
                UserAdministrationError.Forbidden,
                "Managers may create cashier accounts only. Owner accounts are created during initial setup.");
    }

    private static void EnsureCanManageTarget(
        CyberUser actor, CyberUser target, CyberUserRole requestedRole, bool requestedEnabled)
    {
        if (actor.Role == CyberUserRole.Manager &&
            (target.Role != CyberUserRole.Cashier || requestedRole != CyberUserRole.Cashier))
            throw new UserAdministrationException(
                UserAdministrationError.Forbidden,
                "Managers may manage cashier accounts only.");

        if (requestedRole == CyberUserRole.Owner && target.Role != CyberUserRole.Owner)
            throw new UserAdministrationException(
                UserAdministrationError.Forbidden,
                "An existing account cannot be promoted to owner through user management.");

        if (actor.Role == CyberUserRole.Manager && target.Id == actor.Id)
            throw new UserAdministrationException(
                UserAdministrationError.Forbidden,
                "Managers cannot manage their own account through this endpoint.");
    }

    private void WriteAudit(
        CyberUser actor,
        string action,
        string targetType,
        string targetId,
        object details,
        DateTimeOffset now)
    {
        var detailsJson = JsonSerializer.Serialize(details);
        if (detailsJson.Length > 2048)
            throw Invalid("Audit details exceed the permitted size.");

        database.AuditEntries.Add(new CyberAuditEntry
        {
            ActorUserId = actor.Id,
            ActorDisplayNameSnapshot = actor.DisplayName,
            Action = action,
            TargetType = targetType,
            TargetId = targetId,
            DetailsJson = detailsJson,
            OccurredAtUtc = now,
            OccurredAtUtcUnixMilliseconds = now.ToUnixTimeMilliseconds()
        });
    }

    private static CyberManagedUserView ToView(CyberUser user) => new(
        user.Id, user.UserName, user.DisplayName, user.Role.ToString(),
        user.IsEnabled, user.CreatedAtUtc, user.LastLoginAtUtc);

    private static UserAdministrationException Invalid(string message) =>
        new(UserAdministrationError.InvalidRequest, message);
}
