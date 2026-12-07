package com.deeper.gamedesk.billing

/** Where "now" comes from. The Android implementation wraps System and SystemClock. */
interface TimeSource {
    /** Wall clock, epoch milliseconds. The user can change it. */
    fun wallMillis(): Long

    /** Monotonic milliseconds since boot (SystemClock.elapsedRealtime). Unaffected by clock changes. */
    fun elapsedMillis(): Long

    /** Identifies the current boot, so a mark from before a reboot can be recognised. */
    fun bootId(): Long
}

/** A moment captured on all three clocks. Persisted while a session is running. */
data class ClockMark(val wallMillis: Long, val elapsedMillis: Long, val bootId: Long)

enum class SessionStatus { RUNNING, PAUSED, COMPLETED }

/**
 * Everything needed to know how long a session has really been played, in a form that can be
 * stored as plain columns. Elapsed time is NEVER stored as a ticking value: it is recomputed
 * from these timestamps whenever it is shown, so closing the app loses nothing.
 */
data class SessionClockState(
    val status: SessionStatus,
    val startedAtWallMillis: Long,
    /** Play time of all finished segments (before the current run, if any). */
    val accumulatedMillis: Long,
    /** Non-null exactly while RUNNING. */
    val runningSince: ClockMark?,
    /** Non-null exactly when COMPLETED. */

    val endedAtWallMillis: Long?,
) {
    init {
        require(accumulatedMillis >= 0) { "Accumulated time cannot be negative" }
        require((status == SessionStatus.RUNNING) == (runningSince != null)) {
            "runningSince must be set exactly while RUNNING"
        }
        require((status == SessionStatus.COMPLETED) == (endedAtWallMillis != null)) {
            "endedAtWallMillis must be set exactly when COMPLETED"
        }
    }
}

/**
 * The session timer state machine. While running, elapsed time comes from the monotonic clock
 * so changing the phone's date or time cannot change a bill. If the phone rebooted since the
 * segment started (the monotonic clock restarted), the wall clock is used instead, so the time
 * the phone was off still counts: the customer's session did not stop because the phone did.
 * Paused sessions accumulate nothing, across reboots too.
 */
object SessionClock {

    fun start(time: TimeSource): SessionClockState {
        val now = mark(time)
        return SessionClockState(
            status = SessionStatus.RUNNING,
            startedAtWallMillis = now.wallMillis,
            accumulatedMillis = 0L,
            runningSince = now,
            endedAtWallMillis = null,
        )
    }


    /** Total play time so far. Safe to call as often as the UI needs; it writes nothing. */
    fun activeMillis(state: SessionClockState, time: TimeSource): Long {
        val since = state.runningSince ?: return state.accumulatedMillis
        return Math.addExact(state.accumulatedMillis, segmentMillis(since, mark(time)))
    }

    fun pause(state: SessionClockState, time: TimeSource): SessionClockState {
        check(state.status == SessionStatus.RUNNING) { "Only a running session can be paused" }
        return state.copy(
            status = SessionStatus.PAUSED,
            accumulatedMillis = activeMillis(state, time),
            runningSince = null,
        )
    }

    fun resume(state: SessionClockState, time: TimeSource): SessionClockState {
        check(state.status == SessionStatus.PAUSED) { "Only a paused session can be resumed" }
        return state.copy(status = SessionStatus.RUNNING, runningSince = mark(time))
    }

    fun finish(state: SessionClockState, time: TimeSource): SessionClockState {
        check(state.status != SessionStatus.COMPLETED) { "Session is already completed" }
        return state.copy(
            status = SessionStatus.COMPLETED,
            accumulatedMillis = activeMillis(state, time),
            runningSince = null,
            endedAtWallMillis = time.wallMillis(),
        )
    }

    internal fun segmentMillis(from: ClockMark, to: ClockMark): Long {

        val sameBoot = from.bootId == to.bootId && to.elapsedMillis >= from.elapsedMillis
        val delta = if (sameBoot) {
            to.elapsedMillis - from.elapsedMillis
        } else {
            to.wallMillis - from.wallMillis
        }
        return delta.coerceAtLeast(0L)
    }

    private fun mark(time: TimeSource) =
        ClockMark(time.wallMillis(), time.elapsedMillis(), time.bootId())
}
