using System.Diagnostics;

namespace GameDesk.Cyber.Agent.Services;

public sealed record LauncherStateSnapshot(
    bool ServerConnected,
    bool SessionActive,
    bool CanLaunchGames,
    string StatusMessage,
    long? RemainingMilliseconds,
    DateTimeOffset UpdatedAtUtc,
    IReadOnlyList<AgentGameOption> AvailableGames,
    string? SessionDataDirectory = null,
    Guid? SessionId = null,
    bool GameRunning = false);

public sealed class LauncherStateStore
{
    private static readonly TimeSpan MaximumStateAge = TimeSpan.FromSeconds(12);
    private readonly object gate = new();
    private AgentSessionState? session;
    private IReadOnlyList<AgentGameOption> availableGames = [];
    private long lastSuccessfulSyncTimestamp;
    private DateTimeOffset lastUpdatedAtUtc;
    private bool hasSuccessfulSync;
    private string? sessionDataDirectory;

    public void Update(
        AgentSessionState? latestSession,
        IReadOnlyList<AgentGameOption> latestGames,
        DateTimeOffset updatedAtUtc)
    {
        lock (gate)
        {
            session = latestSession;
            sessionDataDirectory = latestSession is null
                ? null
                : SessionWorkspaceCleaner.GetWorkspaceDirectory(latestSession.DeviceId);
            availableGames = latestGames;
            lastUpdatedAtUtc = updatedAtUtc;
            lastSuccessfulSyncTimestamp = Stopwatch.GetTimestamp();
            hasSuccessfulSync = true;
        }
    }

    public LauncherStateSnapshot GetSnapshot(bool gameRunning = false)
    {
        lock (gate)
        {
            if (!hasSuccessfulSync ||
                Stopwatch.GetElapsedTime(lastSuccessfulSyncTimestamp) > MaximumStateAge)
            {
                return new LauncherStateSnapshot(
                    ServerConnected: false,
                    SessionActive: false,
                    CanLaunchGames: false,
                    StatusMessage: "Server connection lost. Please wait for staff.",
                    RemainingMilliseconds: null,
                    UpdatedAtUtc: lastUpdatedAtUtc,
                    AvailableGames: [],
                    SessionId: session?.SessionId,
                    GameRunning: gameRunning);
            }

            if (session is null)
            {
                return new LauncherStateSnapshot(
                    ServerConnected: true,
                    SessionActive: false,
                    CanLaunchGames: false,
                    StatusMessage: "No active session. Please speak to the cashier.",
                    RemainingMilliseconds: null,
                    UpdatedAtUtc: lastUpdatedAtUtc,
                    AvailableGames: [],
                    SessionId: null,
                    GameRunning: gameRunning);
            }

            if (!string.Equals(session.Status, "Running", StringComparison.OrdinalIgnoreCase))
            {
                return new LauncherStateSnapshot(
                    ServerConnected: true,
                    SessionActive: true,
                    CanLaunchGames: false,
                    StatusMessage: "Session paused. Please speak to staff.",
                    RemainingMilliseconds: session.PlannedDurationMilliseconds is { } pausedPlan
                        ? Math.Max(0, pausedPlan - session.ActiveMilliseconds)
                        : null,
                    UpdatedAtUtc: lastUpdatedAtUtc,
                    AvailableGames: [],
                    SessionDataDirectory: sessionDataDirectory,
                    SessionId: session.SessionId,
                    GameRunning: gameRunning);
            }

            var runningMilliseconds = Stopwatch.GetElapsedTime(lastSuccessfulSyncTimestamp).TotalMilliseconds;
            var activeMilliseconds = session.ActiveMilliseconds + Math.Max(0, (long)runningMilliseconds);
            var remaining = session.PlannedDurationMilliseconds is { } planned
                ? Math.Max(0, planned - activeMilliseconds)
                : (long?)null;

            if (remaining is 0)
            {
                return new LauncherStateSnapshot(
                    ServerConnected: true,
                    SessionActive: false,
                    CanLaunchGames: false,
                    StatusMessage: "Session time has ended.",
                    RemainingMilliseconds: 0,
                    UpdatedAtUtc: lastUpdatedAtUtc,
                    AvailableGames: [],
                    SessionDataDirectory: sessionDataDirectory,
                    SessionId: session.SessionId,
                    GameRunning: gameRunning);
            }

            return new LauncherStateSnapshot(
                ServerConnected: true,
                SessionActive: true,
                CanLaunchGames: true,
                StatusMessage: "Your session is active.",
                RemainingMilliseconds: remaining,
                UpdatedAtUtc: lastUpdatedAtUtc,
                AvailableGames: availableGames,
                SessionDataDirectory: sessionDataDirectory,
                SessionId: session.SessionId,
                GameRunning: gameRunning);
        }
    }
}