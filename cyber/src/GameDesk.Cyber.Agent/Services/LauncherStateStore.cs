using System.Diagnostics;

namespace GameDesk.Cyber.Agent.Services;

public sealed record LauncherStateSnapshot(
    bool ServerConnected,
    bool SessionActive,
    bool CanLaunchGames,
    string StatusMessage,
    long? RemainingMilliseconds,
    DateTimeOffset UpdatedAtUtc);

public sealed class LauncherStateStore
{
    private static readonly TimeSpan MaximumStateAge = TimeSpan.FromSeconds(12);
    private readonly object gate = new();
    private AgentSessionState? session;
    private long lastSuccessfulSyncTimestamp;
    private DateTimeOffset lastUpdatedAtUtc;
    private bool hasSuccessfulSync;

    public void Update(AgentSessionState? latestSession, DateTimeOffset updatedAtUtc)
    {
        lock (gate)
        {
            session = latestSession;
            lastUpdatedAtUtc = updatedAtUtc;
            lastSuccessfulSyncTimestamp = Stopwatch.GetTimestamp();
            hasSuccessfulSync = true;
        }
    }

    public LauncherStateSnapshot GetSnapshot()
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
                    UpdatedAtUtc: lastUpdatedAtUtc);
            }

            if (session is null)
            {
                return new LauncherStateSnapshot(
                    ServerConnected: true,
                    SessionActive: false,
                    CanLaunchGames: false,
                    StatusMessage: "No active session. Please speak to the cashier.",
                    RemainingMilliseconds: null,
                    UpdatedAtUtc: lastUpdatedAtUtc);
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
                    UpdatedAtUtc: lastUpdatedAtUtc);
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
                    UpdatedAtUtc: lastUpdatedAtUtc);
            }

            return new LauncherStateSnapshot(
                ServerConnected: true,
                SessionActive: true,
                CanLaunchGames: true,
                StatusMessage: "Your session is active.",
                RemainingMilliseconds: remaining,
                UpdatedAtUtc: lastUpdatedAtUtc);
        }
    }
}