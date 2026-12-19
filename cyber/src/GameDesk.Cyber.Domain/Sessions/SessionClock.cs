namespace GameDesk.Cyber.Domain.Sessions;

/// <summary>Injectable clocks make session timing deterministic and testable.</summary>
public interface ITimeSource
{
    long WallMilliseconds { get; }
    long MonotonicMilliseconds { get; }
    long BootId { get; }
}

public readonly record struct ClockMark(
    long WallMilliseconds,
    long MonotonicMilliseconds,
    long BootId);

public enum SessionStatus
{
    Running,
    Paused,
    Completed
}

/// <summary>
/// Durable session timing state. A running mark is present only while Running;
/// an end wall-clock mark is present only after completion.
/// </summary>
public sealed record SessionClockState
{
    public SessionClockState(
        SessionStatus status,
        long startedAtWallMilliseconds,
        long accumulatedMilliseconds,
        ClockMark? runningSince,
        long? endedAtWallMilliseconds)
    {
        if (accumulatedMilliseconds < 0)
            throw new ArgumentOutOfRangeException(nameof(accumulatedMilliseconds));
        if ((status == SessionStatus.Running) != runningSince.HasValue)
            throw new ArgumentException("Running mark must exist exactly while running.", nameof(runningSince));
        if ((status == SessionStatus.Completed) != endedAtWallMilliseconds.HasValue)
            throw new ArgumentException("End mark must exist exactly when completed.", nameof(endedAtWallMilliseconds));

        Status = status;
        StartedAtWallMilliseconds = startedAtWallMilliseconds;
        AccumulatedMilliseconds = accumulatedMilliseconds;
        RunningSince = runningSince;
        EndedAtWallMilliseconds = endedAtWallMilliseconds;
    }

    public SessionStatus Status { get; }
    public long StartedAtWallMilliseconds { get; }
    public long AccumulatedMilliseconds { get; }
    public ClockMark? RunningSince { get; }
    public long? EndedAtWallMilliseconds { get; }
}

/// <summary>
/// Session timing state machine ported from the existing Android SessionClock.
/// Same-boot segments use monotonic time, so wall-clock edits cannot change a bill.
/// When a device reboot is detected through BootId, elapsed wall time is used for
/// that segment, matching the existing Android recovery behavior.
/// </summary>
public static class SessionClock
{
    public static SessionClockState Start(ITimeSource time)
    {
        ArgumentNullException.ThrowIfNull(time);
        var mark = Capture(time);
        return new SessionClockState(
            SessionStatus.Running,
            mark.WallMilliseconds,
            0,
            mark,
            null);
    }

    public static long ActiveMilliseconds(SessionClockState state, ITimeSource time)
    {
        ArgumentNullException.ThrowIfNull(state);
        ArgumentNullException.ThrowIfNull(time);

        if (state.Status == SessionStatus.Completed)
            return state.AccumulatedMilliseconds;

        if (state.RunningSince is not { } since)
            return state.AccumulatedMilliseconds;

        return checked(state.AccumulatedMilliseconds + SegmentMilliseconds(since, Capture(time)));
    }

    public static SessionClockState Pause(SessionClockState state, ITimeSource time)
    {
        EnsureStatus(state, SessionStatus.Running);
        return new SessionClockState(
            SessionStatus.Paused,
            state.StartedAtWallMilliseconds,
            ActiveMilliseconds(state, time),
            null,
            null);
    }

    public static SessionClockState Resume(SessionClockState state, ITimeSource time)
    {
        EnsureStatus(state, SessionStatus.Paused);
        return new SessionClockState(
            SessionStatus.Running,
            state.StartedAtWallMilliseconds,
            state.AccumulatedMilliseconds,
            Capture(time),
            null);
    }

    public static SessionClockState Finish(SessionClockState state, ITimeSource time)
    {
        ArgumentNullException.ThrowIfNull(state);
        if (state.Status == SessionStatus.Completed)
            throw new InvalidOperationException("Session is already completed.");

        return new SessionClockState(
            SessionStatus.Completed,
            state.StartedAtWallMilliseconds,
            ActiveMilliseconds(state, time),
            null,
            time.WallMilliseconds);
    }

    public static long SegmentMilliseconds(ClockMark from, ClockMark to)
    {
        var sameBoot = from.BootId == to.BootId &&
                       to.MonotonicMilliseconds >= from.MonotonicMilliseconds;
        var delta = sameBoot
            ? checked(to.MonotonicMilliseconds - from.MonotonicMilliseconds)
            : checked(to.WallMilliseconds - from.WallMilliseconds);

        return Math.Max(0, delta);
    }

    private static ClockMark Capture(ITimeSource time) =>
        new(time.WallMilliseconds, time.MonotonicMilliseconds, time.BootId);

    private static void EnsureStatus(SessionClockState state, SessionStatus expected)
    {
        ArgumentNullException.ThrowIfNull(state);
        if (state.Status != expected)
            throw new InvalidOperationException($"Expected {expected} but session is {state.Status}.");
    }
}
