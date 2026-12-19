using GameDesk.Cyber.Domain.Sessions;
using Xunit;

namespace GameDesk.Cyber.Domain.Tests.Sessions;

public sealed class SessionExpiryAlertTrackerTests
{
    [Fact]
    public void RunningSessionRaisesWarningOnlyOnceForItsCurrentSchedule()
    {
        var tracker = new SessionExpiryAlertTracker();
        var sessionId = Guid.NewGuid();

        var first = tracker.Evaluate(sessionId, true, 60 * 60_000, 0, 5 * 60_000, 5 * 60_000);
        var repeated = tracker.Evaluate(sessionId, true, 60 * 60_000, 0, 4 * 60_000, 5 * 60_000);
        var later = tracker.Evaluate(sessionId, true, 60 * 60_000, 0, 60_000, 5 * 60_000);

        Assert.True(first.ShouldAlert);
        Assert.False(repeated.ShouldAlert);
        Assert.False(later.ShouldAlert);
        Assert.True(first.ScheduleChanged);
        Assert.False(repeated.ScheduleChanged);
    }

    [Fact]
    public void ChangingSessionDurationResetsWarningForTheNewEndTime()
    {
        var tracker = new SessionExpiryAlertTracker();
        var sessionId = Guid.NewGuid();

        Assert.True(tracker.Evaluate(sessionId, true, 60 * 60_000, 0,
            5 * 60_000, 5 * 60_000).ShouldAlert);

        var extended = tracker.Evaluate(sessionId, true, 60 * 60_000, 30 * 60_000,
            30 * 60_000, 5 * 60_000);

        Assert.False(extended.ShouldAlert);
        Assert.True(extended.ScheduleChanged);

        var newWarning = tracker.Evaluate(sessionId, true, 60 * 60_000, 30 * 60_000,
            5 * 60_000, 5 * 60_000);
        Assert.True(newWarning.ShouldAlert);
        Assert.False(newWarning.ScheduleChanged);
    }

    [Fact]
    public void RestoringDeliveredSchedulePreventsDuplicateAfterManagerRestart()
    {
        var sessionId = Guid.NewGuid();
        var tracker = new SessionExpiryAlertTracker();
        tracker.RestoreAlertedSchedule(sessionId, 60 * 60_000);

        var decision = tracker.Evaluate(sessionId, true, 60 * 60_000, 0,
            2 * 60_000, 5 * 60_000);

        Assert.False(decision.ShouldAlert);
        Assert.False(decision.ScheduleChanged);
    }

    [Fact]
    public void PausedSessionsDoNotAlertAndRemovedSessionsForgetTheirSchedule()
    {
        var tracker = new SessionExpiryAlertTracker();
        var sessionId = Guid.NewGuid();
        var otherSessionId = Guid.NewGuid();

        var paused = tracker.Evaluate(sessionId, false, 10 * 60_000, 0,
            2 * 60_000, 5 * 60_000);
        Assert.False(paused.ShouldAlert);

        tracker.Evaluate(otherSessionId, true, 10 * 60_000, 0,
            2 * 60_000, 5 * 60_000);
        var removed = tracker.RetainOnly(new HashSet<Guid> { sessionId });

        Assert.Contains(otherSessionId, removed);
        Assert.True(tracker.Evaluate(otherSessionId, true, 10 * 60_000, 0,
            2 * 60_000, 5 * 60_000).ShouldAlert);
    }
}
