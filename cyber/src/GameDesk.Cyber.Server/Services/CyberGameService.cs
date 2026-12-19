using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Services;

public sealed record SaveCyberGameRequest(
    string Name,
    string Description,
    string Category,
    int SortOrder,
    bool IsEnabled);

public sealed record CyberGameCatalogItem(
    Guid GameId,
    string Name,
    string Description,
    string Category,
    int SortOrder,
    bool IsEnabled,
    int InstalledDeviceCount);

public sealed record SaveCyberGameInstallationRequest(
    string ExecutablePath,
    string? WorkingDirectory,
    string? Arguments,
    bool IsEnabled,
    bool CustomerDataIsolationVerified,
    string? CustomerDataReviewNotes);

public sealed record CyberGameInstallationView(
    Guid GameId,
    Guid DeviceId,
    string ExecutablePath,
    string WorkingDirectory,
    string Arguments,
    bool IsEnabled,
    bool CustomerDataIsolationVerified,
    string CustomerDataReviewNotes,
    DateTimeOffset? CustomerDataReviewedAtUtc,
    DateTimeOffset UpdatedAtUtc);

public sealed record AgentGameOption(
    Guid GameId,
    string Name,
    string Description,
    string Category);

public sealed record AgentGameLaunchGrant(
    Guid GameId,
    Guid SessionId,
    string GameName,
    string ExecutablePath,
    string WorkingDirectory,
    string Arguments,
    bool CustomerDataIsolationVerified);

public sealed class CyberGameService(
    CyberDbContext database,
    CyberSessionService sessions,
    TimeProvider timeProvider)
{
    public async Task<IReadOnlyList<CyberGameCatalogItem>> GetCatalogAsync(
        CancellationToken cancellationToken)
    {
        var games = await database.Games.AsNoTracking()
            .Include(x => x.Installations)
            .OrderBy(x => x.SortOrder)
            .ThenBy(x => x.Name)
            .ToListAsync(cancellationToken);

        return games.Select(x => new CyberGameCatalogItem(
            x.Id, x.Name, x.Description, x.Category, x.SortOrder, x.IsEnabled,
            x.Installations.Count(i => i.IsEnabled && i.CustomerDataIsolationVerified))).ToList();
    }

    public async Task<CyberGameCatalogItem> CreateAsync(
        SaveCyberGameRequest request,
        CancellationToken cancellationToken)
    {
        ValidateGame(request);
        var name = request.Name.Trim();

        if (await database.Games.AnyAsync(x => x.Name == name, cancellationToken))
            throw new InvalidOperationException("A game with this name already exists.");

        var now = timeProvider.GetUtcNow();
        var game = new CyberGame
        {
            Name = name,
            Description = request.Description.Trim(),
            Category = request.Category.Trim(),
            SortOrder = request.SortOrder,
            IsEnabled = request.IsEnabled,
            CreatedAtUtc = now,
            UpdatedAtUtc = now
        };

        database.Games.Add(game);
        await database.SaveChangesAsync(cancellationToken);
        return ToCatalogItem(game, 0);
    }

    public async Task<CyberGameCatalogItem?> UpdateAsync(
        Guid gameId,
        SaveCyberGameRequest request,
        CancellationToken cancellationToken)
    {
        ValidateGame(request);
        var game = await database.Games.Include(x => x.Installations)
            .SingleOrDefaultAsync(x => x.Id == gameId, cancellationToken);
        if (game is null)
            return null;

        var name = request.Name.Trim();
        if (await database.Games.AnyAsync(
                x => x.Id != gameId && x.Name == name, cancellationToken))
            throw new InvalidOperationException("A game with this name already exists.");

        game.Name = name;
        game.Description = request.Description.Trim();
        game.Category = request.Category.Trim();
        game.SortOrder = request.SortOrder;
        game.IsEnabled = request.IsEnabled;
        game.UpdatedAtUtc = timeProvider.GetUtcNow();

        await database.SaveChangesAsync(cancellationToken);
        return ToCatalogItem(game, game.Installations.Count(x => x.IsEnabled && x.CustomerDataIsolationVerified));
    }

    public async Task<CyberGameInstallationView?> SaveInstallationAsync(
        Guid deviceId,
        Guid gameId,
        SaveCyberGameInstallationRequest request,
        CancellationToken cancellationToken)
    {
        var executable = ValidateWindowsExecutablePath(request.ExecutablePath);
        var workingDirectory = string.IsNullOrWhiteSpace(request.WorkingDirectory)
            ? Path.GetDirectoryName(executable)!
            : ValidateWindowsDirectoryPath(request.WorkingDirectory);
        var arguments = request.Arguments?.Trim() ?? string.Empty;
        var reviewNotes = request.CustomerDataReviewNotes?.Trim() ?? string.Empty;

        if (arguments.Length > 1024 || arguments.Any(char.IsControl))
            throw new ArgumentException("Launch arguments are too long or contain invalid characters.");

        var gameExists = await database.Games.AnyAsync(
            x => x.Id == gameId, cancellationToken);
        var deviceExists = await database.Devices.AnyAsync(
            x => x.Id == deviceId && x.IsEnabled, cancellationToken);
        if (!gameExists || !deviceExists)
            return null;

        var installation = await database.GameInstallations.SingleOrDefaultAsync(
            x => x.GameId == gameId && x.DeviceId == deviceId, cancellationToken);

        var launchConfigurationChanged = installation is null ||
            !string.Equals(installation.ExecutablePath, executable, StringComparison.OrdinalIgnoreCase) ||
            !string.Equals(installation.WorkingDirectory, workingDirectory, StringComparison.OrdinalIgnoreCase) ||
            !string.Equals(installation.Arguments, arguments, StringComparison.Ordinal);

        if (installation is null)
        {
            installation = new CyberGameInstallation
            {
                GameId = gameId,
                DeviceId = deviceId
            };
            database.GameInstallations.Add(installation);
        }

        // A changed executable, working directory, or argument list can alter where
        // a title writes saves/caches. Require a second, explicit review after those
        // settings are saved; a previously checked box must not carry forward.
        var reviewVerified = request.CustomerDataIsolationVerified && !launchConfigurationChanged;
        if (reviewVerified &&
            (reviewNotes.Length is < 30 or > 500 || reviewNotes.Any(char.IsControl)))
            throw new ArgumentException(
                "A verified game requires 30 to 500 characters describing where its saves, caches, and user data were checked.");

        installation.ExecutablePath = executable;
        installation.WorkingDirectory = workingDirectory;
        installation.Arguments = arguments;
        installation.IsEnabled = request.IsEnabled;
        installation.CustomerDataIsolationVerified = reviewVerified;
        installation.CustomerDataReviewNotes = reviewVerified ? reviewNotes : string.Empty;
        installation.CustomerDataReviewedAtUtc = reviewVerified ? timeProvider.GetUtcNow() : null;
        installation.UpdatedAtUtc = timeProvider.GetUtcNow();

        await database.SaveChangesAsync(cancellationToken);
        return ToInstallationView(installation);
    }

    public async Task<IReadOnlyList<CyberGameInstallationView>> GetDeviceInstallationsAsync(
        Guid deviceId,
        CancellationToken cancellationToken)
    {
        var installations = await database.GameInstallations.AsNoTracking()
            .Where(x => x.DeviceId == deviceId)
            .ToListAsync(cancellationToken);
        return installations.Select(ToInstallationView).ToList();
    }

    public async Task<IReadOnlyList<AgentGameOption>> GetAvailableGamesForDeviceAsync(
        Guid deviceId,
        CancellationToken cancellationToken)
    {
        var session = await sessions.GetOpenSessionForDeviceAsync(deviceId, cancellationToken);
        if (session is null || !string.Equals(session.Status, "Running", StringComparison.Ordinal))
            return [];

        if (session.PlannedDurationMilliseconds is { } planned &&
            session.ActiveMilliseconds >= planned)
            return [];

        return await database.GameInstallations.AsNoTracking()
            .Where(x => x.DeviceId == deviceId && x.IsEnabled && x.Game.IsEnabled &&
                        x.CustomerDataIsolationVerified)
            .OrderBy(x => x.Game.SortOrder)
            .ThenBy(x => x.Game.Name)
            .Select(x => new AgentGameOption(
                x.GameId,
                x.Game.Name,
                x.Game.Description,
                x.Game.Category))
            .ToListAsync(cancellationToken);
    }

    public async Task<AgentGameLaunchGrant?> AuthorizeLaunchAsync(
        Guid deviceId,
        Guid gameId,
        CancellationToken cancellationToken)
    {
        var session = await sessions.GetOpenSessionForDeviceAsync(deviceId, cancellationToken);
        if (session is null ||
            !string.Equals(session.Status, "Running", StringComparison.Ordinal) ||
            (session.PlannedDurationMilliseconds is { } planned &&
             session.ActiveMilliseconds >= planned))
            return null;

        var installation = await database.GameInstallations.AsNoTracking()
            .Include(x => x.Game)
            .SingleOrDefaultAsync(
                x => x.DeviceId == deviceId &&
                     x.GameId == gameId &&
                     x.IsEnabled &&
                     x.Game.IsEnabled &&
                     x.CustomerDataIsolationVerified,
                cancellationToken);

        if (installation is null)
            return null;

        return new AgentGameLaunchGrant(
            installation.GameId,
            session.SessionId,
            installation.Game.Name,
            installation.ExecutablePath,
            installation.WorkingDirectory,
            installation.Arguments,
            installation.CustomerDataIsolationVerified);
    }

    private static void ValidateGame(SaveCyberGameRequest request)
    {
        if (string.IsNullOrWhiteSpace(request.Name) || request.Name.Trim().Length > 100 ||
            string.IsNullOrWhiteSpace(request.Description) || request.Description.Trim().Length > 500 ||
            string.IsNullOrWhiteSpace(request.Category) || request.Category.Trim().Length > 40 ||
            request.SortOrder is < 0 or > 100_000 ||
            request.Name.Any(char.IsControl) ||
            request.Description.Any(char.IsControl) ||
            request.Category.Any(char.IsControl))
            throw new ArgumentException("Game details are invalid.");
    }

    private static string ValidateWindowsExecutablePath(string? value)
    {
        if (string.IsNullOrWhiteSpace(value) || value.Length > 1024 ||
            value.Any(char.IsControl) ||
            !Path.IsPathFullyQualified(value) ||
            value.StartsWith(@"\", StringComparison.Ordinal) ||
            !string.Equals(Path.GetExtension(value), ".exe", StringComparison.OrdinalIgnoreCase))
            throw new ArgumentException("Enter a full local Windows path to an EXE file. Network and relative paths are not allowed.");

        return Path.GetFullPath(value);
    }

    private static string ValidateWindowsDirectoryPath(string value)
    {
        if (value.Length > 1024 || value.Any(char.IsControl) ||
            !Path.IsPathFullyQualified(value) ||
            value.StartsWith(@"\", StringComparison.Ordinal))
            throw new ArgumentException("The working directory must be a full local Windows path.");

        return Path.GetFullPath(value);
    }

    private static CyberGameCatalogItem ToCatalogItem(CyberGame game, int installedCount) =>
        new(game.Id, game.Name, game.Description, game.Category, game.SortOrder,
            game.IsEnabled, installedCount);

    private static CyberGameInstallationView ToInstallationView(CyberGameInstallation installation) =>
        new(installation.GameId, installation.DeviceId, installation.ExecutablePath,
            installation.WorkingDirectory, installation.Arguments, installation.IsEnabled,
            installation.CustomerDataIsolationVerified, installation.CustomerDataReviewNotes,
            installation.CustomerDataReviewedAtUtc, installation.UpdatedAtUtc);
}