using GameDesk.Cyber.Agent.Services;
using Xunit;

namespace GameDesk.Cyber.Agent.Tests;

public sealed class LauncherStateStoreTests
{
    [Fact]
    public void RemainingTimeUsesOnlyServerReportedActiveMilliseconds()
    {
        var store = new LauncherStateStore();
        var sessionId = Guid.NewGuid();
        var deviceId = Guid.NewGuid();

        store.Update(
            new AgentSessionState(
                sessionId, deviceId, "PC-01", null, "Running",
                DateTimeOffset.UtcNow, null, 40_000, 0, 6000, 100_000, 60_000),
            [],
            DateTimeOffset.UtcNow);

        var first = store.GetSnapshot();
        Assert.Equal(60_000, first.RemainingMilliseconds);

        // A later server snapshot is the only thing allowed to move the countdown.
        store.Update(
            new AgentSessionState(
                sessionId, deviceId, "PC-01", null, "Running",
                DateTimeOffset.UtcNow, null, 75_000, 0, 6000, 100_000, 25_000),
            [],
            DateTimeOffset.UtcNow);

        var second = store.GetSnapshot();
        Assert.Equal(25_000, second.RemainingMilliseconds);
        Assert.True(second.CanLaunchGames);
    }

    [Fact]
    public void PausedSessionUsesFrozenServerTimeWithoutLocalInterpolation()
    {
        var store = new LauncherStateStore();
        store.Update(
            new AgentSessionState(
                Guid.NewGuid(), Guid.NewGuid(), "PC-02", null, "Paused",
                DateTimeOffset.UtcNow, null, 45_000, 0, 6000, 100_000, 55_000),
            [],
            DateTimeOffset.UtcNow);

        var snapshot = store.GetSnapshot();

        Assert.Equal(55_000, snapshot.RemainingMilliseconds);
        Assert.False(snapshot.CanLaunchGames);
        Assert.True(snapshot.SessionActive);
    }
}
