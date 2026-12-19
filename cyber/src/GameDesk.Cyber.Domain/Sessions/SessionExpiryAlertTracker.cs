namespace GameDesk.Cyber.Domain.Sessions;

public readonly record struct SessionExpiryAlertDecision(bool ShouldAlert, bool ScheduleChanged);

/// <summary>
/// Tracks one warning per session schedule. A changed planned duration resets the
/// warning so the new end time can be announced; running countdown ticks do not.
/// </summary>
public sealed class SessionExpiryAlertTracker
{
    private readonly Dictionary<Guid, ScheduleState> _sessions = [];

    public void RestoreAlertedSchedule(Guid sessionId, long scheduleMilliseconds)
    {
        if (sessionId == Guid.Empty || scheduleMilliseconds < 0)
            throw new ArgumentOutOfRangeException(nameof(scheduleMilliseconds));
        _sessions[sessionId] = new ScheduleState(scheduleMilliseconds, true);
    }

    public SessionExpiryAlertDecision Evaluate(
        Guid sessionId,
        bool isRunning,
        long? plannedDurationMilliseconds,
        long extraPurchasedMilliseconds,
        long? remainingMilliseconds,
        long leadTimeMilliseconds)
    {
        if (sessionId == Guid.Empty)
            throw new ArgumentException("A session ID is required.", nameof(sessionId));
        if (extraPurchasedMilliseconds < 0)
            throw new ArgumentOutOfRangeException(nameof(extraPurchasedMilliseconds));
        if (leadTimeMilliseconds < 0)
            throw new ArgumentOutOfRangeException(nameof(leadTimeMilliseconds));

        if (plannedDurationMilliseconds is null)
        {
            var removed = _sessions.Remove(sessionId);
            return new SessionExpiryAlertDecision(false, removed);
        }

        if (plannedDurationMilliseconds.Value < 0)
            throw new ArgumentOutOfRangeException(nameof(plannedDurationMilliseconds));

        var schedule = checked(plannedDurationMilliseconds.Value + extraPurchasedMilliseconds);
        var changed = false;
        if (!_sessions.TryGetValue(sessionId, out var state) || state.ScheduleMilliseconds != schedule)
        {
            state = new ScheduleState(schedule, false);
            _sessions[sessionId] = state;
            changed = true;
        }

        if (!isRunning || remainingMilliseconds is null || remainingMilliseconds.Value > leadTimeMilliseconds || state.Alerted)
            return new SessionExpiryAlertDecision(false, changed);

        _sessions[sessionId] = state with { Alerted = true };
        return new SessionExpiryAlertDecision(true, changed);
    }

    public IReadOnlyList<Guid> RetainOnly(IReadOnlySet<Guid> activeSessionIds)
    {
        var removed = _sessions.Keys.Where(id => !activeSessionIds.Contains(id)).ToArray();
        foreach (var id in removed)
            _sessions.Remove(id);
        return removed;
    }

    private sealed record ScheduleState(long ScheduleMilliseconds, bool Alerted);
}
