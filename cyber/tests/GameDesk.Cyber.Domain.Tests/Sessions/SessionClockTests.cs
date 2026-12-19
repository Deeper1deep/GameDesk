using GameDesk.Cyber.Domain.Sessions;

namespace GameDesk.Cyber.Domain.Tests.Sessions;

public sealed class SessionClockTests
{
    [Fact]
    public void RunningSessionUsesMonotonicClockWhenWallClockChanges()
    {
        var time = new FakeTimeSource { WallMilliseconds = 1_000_000, MonotonicMilliseconds = 50_000, BootId = 1 };
        var state = SessionClock.Start(time);

        time.MonotonicMilliseconds += 90_000;
        time.WallMilliseconds -= 3_600_000;

        Assert.Equal(90_000, SessionClock.ActiveMilliseconds(state, time));
    }

    [Fact]
    public void PauseStopsAccumulationAndResumeStartsANewSegment()
    {
        var time = new FakeTimeSource { WallMilliseconds = 10_000, MonotonicMilliseconds = 10_000, BootId = 7 };
        var state = SessionClock.Start(time);

        time.MonotonicMilliseconds += 20_000;
        state = SessionClock.Pause(state, time);
        Assert.Equal(20_000, state.AccumulatedMilliseconds);

        time.MonotonicMilliseconds += 120_000;
        Assert.Equal(20_000, SessionClock.ActiveMilliseconds(state, time));

        state = SessionClock.Resume(state, time);
        time.MonotonicMilliseconds += 15_000;
        Assert.Equal(35_000, SessionClock.ActiveMilliseconds(state, time));
    }

    [Fact]
    public void RebootUsesWallClockForTheInterruptedSegment()
    {
        var time = new FakeTimeSource { WallMilliseconds = 100_000, MonotonicMilliseconds = 90_000, BootId = 1 };
        var state = SessionClock.Start(time);

        time.WallMilliseconds += 75_000;
        time.MonotonicMilliseconds = 5_000;
        time.BootId = 2;

        Assert.Equal(75_000, SessionClock.ActiveMilliseconds(state, time));
    }

    [Fact]
    public void WallClockRollbackAcrossRebootNeverCreatesNegativeTime()
    {
        var from = new ClockMark(100_000, 90_000, 1);
        var to = new ClockMark(50_000, 5_000, 2);
        Assert.Equal(0, SessionClock.SegmentMilliseconds(from, to));
    }

    [Fact]
    public void FinishFreezesFinalActiveDuration()
    {
        var time = new FakeTimeSource { WallMilliseconds = 1_000, MonotonicMilliseconds = 2_000, BootId = 9 };
        var state = SessionClock.Start(time);
        time.MonotonicMilliseconds += 42_000;

        state = SessionClock.Finish(state, time);
        time.MonotonicMilliseconds += 10_000;

        Assert.Equal(SessionStatus.Completed, state.Status);
        Assert.Equal(42_000, state.AccumulatedMilliseconds);
        Assert.Equal(1_000, state.StartedAtWallMilliseconds);
        Assert.Equal(1_000, state.EndedAtWallMilliseconds);
        Assert.Equal(42_000, SessionClock.ActiveMilliseconds(state, time));
    }

    [Fact]
    public void InvalidStateTransitionsAreRejected()
    {
        var time = new FakeTimeSource();
        var state = SessionClock.Start(time);
        Assert.Throws<InvalidOperationException>(() => SessionClock.Resume(state, time));
        state = SessionClock.Pause(state, time);
        Assert.Throws<InvalidOperationException>(() => SessionClock.Pause(state, time));
        state = SessionClock.Finish(state, time);
        Assert.Throws<InvalidOperationException>(() => SessionClock.Finish(state, time));
    }

    private sealed class FakeTimeSource : ITimeSource
    {
        public long WallMilliseconds { get; set; }
        public long MonotonicMilliseconds { get; set; }
        public long BootId { get; set; }
    }
}
