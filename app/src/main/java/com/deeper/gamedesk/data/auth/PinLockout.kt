package com.deeper.gamedesk.data.auth

import android.content.SharedPreferences
import com.deeper.gamedesk.billing.TimeSource

/**
 * Brute-force throttle for the shared PIN (C1), shared by the lock screen,
 * staff-mode activation and owner recovery: all three verify the same PIN, so
 * they share one counter and one lockout — guessing through a different door
 * buys no fresh attempts.
 *
 * Policy: 5 consecutive wrong PINs lock the app for 15 minutes. The counter and the
 * lockout deadline live in SharedPreferences, not in memory, so killing the app (or
 * rotating the device) does not reset them — an attacker cannot just relaunch to get
 * 5 fresh guesses. A correct PIN clears both values.
 *
 * Attempts made while the lockout is already running do not extend it: otherwise
 * anyone could keep the owner locked out forever by tapping at the lock screen.
 * The throttle guards the lock screen only ([SettingsViewModel.unlock]); changing or
 * removing the PIN from inside Settings happens after the owner already unlocked the
 * app, so those paths are not counted here.
 */
class PinLockout(
    private val prefs: SharedPreferences,
    private val time: TimeSource,
) {
    data class State(val failedAttempts: Int = 0, val lockedUntilWall: Long = 0L) {
        fun isLocked(nowWall: Long): Boolean = nowWall < lockedUntilWall

        /** Whole minutes left, rounded up so a lockout never displays as "0 minutes". */
        fun remainingMinutes(nowWall: Long): Long =
            if (!isLocked(nowWall)) 0L else (lockedUntilWall - nowWall + 59_999L) / 60_000L
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        const val LOCKOUT_MILLIS = 15L * 60_000L
        private const val KEY_FAILED_ATTEMPTS = "failedAttempts"
        private const val KEY_LOCKED_UNTIL_WALL = "lockedUntilWall"
    }

    fun state(): State = State(
        failedAttempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0),
        lockedUntilWall = prefs.getLong(KEY_LOCKED_UNTIL_WALL, 0L),
    )

    fun isLocked(): Boolean = state().isLocked(time.wallMillis())

    /**
     * Records one wrong PIN and returns the new state. The 5th consecutive failure
     * starts the 15-minute lockout and resets the counter; a failure during a lockout
     * changes nothing.
     */
    fun recordFailure(): State {
        val now = time.wallMillis()
        val current = state()
        if (current.isLocked(now)) return current
        val attempts = current.failedAttempts + 1
        val next = if (attempts >= MAX_ATTEMPTS) State(0, now + LOCKOUT_MILLIS) else State(attempts, 0L)
        save(next)
        return next
    }

    /** Records a correct PIN: the counter and any lockout are cleared. */
    fun recordSuccess(): State {
        val cleared = State()
        save(cleared)
        return cleared
    }

    private fun save(state: State) {
        prefs.edit()
            .putInt(KEY_FAILED_ATTEMPTS, state.failedAttempts)
            .putLong(KEY_LOCKED_UNTIL_WALL, state.lockedUntilWall)
            .apply()
    }
}
