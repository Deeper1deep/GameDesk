package com.deeper.gamedesk.billing

/** Rules for sessions started with a planned duration (a countdown). Pure logic, no Android. */
object PlannedTime {

    /** Time left; negative once the planned time has been exceeded (overtime). */
    fun remainingMillis(plannedMillis: Long, activeMillis: Long): Long = plannedMillis - activeMillis

    /** True when the automatic stop is armed and the planned time has been reached. */
    fun autoStopDue(plannedMillis: Long?, autoStop: Boolean, activeMillis: Long): Boolean =
        autoStop && plannedMillis != null && activeMillis >= plannedMillis

    /**
     * Pauses a running session with its play time capped at the planned duration, even if the app
     * only notices later (closed app, dead battery...). The customer is never charged for the
     * time after the planned end unless the owner resumes the session on purpose.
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
}
