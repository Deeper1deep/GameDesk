package com.deeper.gamedesk.billing

/**
 * Rules for sessions started with a planned duration (a countdown). Pure logic, no Android.
 *
 * The planned end is a hard billing boundary, not a suggestion: a session with a planned
 * duration never bills past it. The automatic stop pauses the session at the planned end
 * and raises the alert; the finish-time cap holds even when the stop itself was missed
 * (closed app, dead battery). The only way past the planned end is a recorded extension
 * (see SessionRepository.extend), which moves the planned end itself — so the bill grows
 * by exactly the time that was added, never by a rounded block, and never by a gap
 * between the planned end and the extension.
 */
object PlannedTime {

    /** Time left; negative once the planned time has been exceeded (overtime). */
    fun remainingMillis(plannedMillis: Long, activeMillis: Long): Long = plannedMillis - activeMillis

    /** True when the session has a planned duration and the planned time has been reached. */
    fun autoStopDue(plannedMillis: Long?, activeMillis: Long): Boolean =
        plannedMillis != null && activeMillis >= plannedMillis

    /**
     * Pauses a running session with its play time capped at the planned duration, even if the app
     * only notices later (closed app, dead battery...). The customer is never charged for the
     * time after the planned end unless the owner records an extension.
     */
    fun pauseAtPlannedEnd(state: SessionClockState, time: TimeSource, plannedMillis: Long): SessionClockState {
        require(plannedMillis > 0) { "Planned time must be positive" }
        check(state.status == SessionStatus.RUNNING) { "Only a running session can be stopped" }
        val active = SessionClock.activeMillis(state, time)
        return state.copy(
            status = SessionStatus.PAUSED,
            accumulatedMillis = minOf(active, plannedMillis),
            runningSince = null,
        )
    }

    /**
     * Play time to bill when a session is finished. A planned session is never billed past
     * its planned end — even when the automatic stop itself missed and finish() is what ends
     * the session, and even when the owner resumed the session after the stop without
     * extending it: the extra time adds nothing until an extension moves the planned end.
     * An open-ended session (no planned duration) bills its full play time.
     */
    fun cappedActiveMillis(plannedMillis: Long?, activeMillis: Long): Long =
        if (plannedMillis != null) minOf(activeMillis, plannedMillis) else activeMillis
}
