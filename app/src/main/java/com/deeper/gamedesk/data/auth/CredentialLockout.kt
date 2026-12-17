package com.deeper.gamedesk.data.auth

import android.content.SharedPreferences
import com.deeper.gamedesk.billing.TimeSource
import java.security.MessageDigest

/**
 * Persistent, progressive brute-force throttle for employee credentials (sign-in passcode and
 * quick PIN), one independent counter per *subject* (a phone number or a staff id).
 *
 * Policy: the first [FREE_ATTEMPTS] wrong guesses cost nothing; every further consecutive failure
 * starts a lockout that grows 30s, 1m, 2m, 5m, then 15m for good. The counter is NOT reset when a
 * lockout expires, so an attacker who waits it out gets one guess per lockout window instead of five
 * fresh ones; only a successful authentication ([recordSuccess]) clears it. A guess made while
 * locked is not verified and changes nothing, so tapping at the screen cannot extend a lockout.
 *
 * State lives in SharedPreferences, so killing the process or restarting the app does not reset it.
 * A lockout is honoured if EITHER the wall clock or the monotonic clock (same boot) says it is still
 * running, so setting the clock back does not shorten it; a reboot falls back to the wall deadline.
 *
 * Unknown phone numbers are tracked exactly like registered ones — the subject is a hash of the
 * normalised phone — so lockout behaviour never reveals whether an account exists, and no phone
 * number is stored in the clear.
 */
class CredentialLockout(
    private val prefs: SharedPreferences,
    private val time: TimeSource,
) {
    data class State(
        val failedAttempts: Int = 0,
        val remainingMillis: Long = 0L,
    ) {
        val isLocked: Boolean get() = remainingMillis > 0L
    }

    fun state(subject: String): State {
        val key = key(subject)
        val failed = prefs.getInt("f_$key", 0)
        return State(failed, remainingMillis(key))
    }

    fun isLocked(subject: String): Boolean = state(subject).isLocked

    /**
     * Records one wrong credential. A failure while already locked is ignored (not counted, not
     * extended). Returns the state after the failure.
     */
    fun recordFailure(subject: String): State {
        val key = key(subject)
        val current = prefs.getInt("f_$key", 0)
        if (remainingMillis(key) > 0L) return State(current, remainingMillis(key))
        val failed = current + 1
        val delay = delayFor(failed)
        val editor = prefs.edit().putInt("f_$key", failed)
        if (delay > 0L) {
            editor
                .putLong("w_$key", time.wallMillis() + delay)
                .putLong("e_$key", time.elapsedMillis() + delay)
                .putLong("b_$key", time.bootId())
        }
        editor.commit()
        return State(failed, remainingMillis(key).coerceAtLeast(delay))
    }

    /** A successful authentication clears this subject's counter and lockout. */
    fun recordSuccess(subject: String) {
        val key = key(subject)
        prefs.edit()
            .remove("f_$key").remove("w_$key").remove("e_$key").remove("b_$key")
            .commit()
    }

    private fun remainingMillis(key: String): Long {
        val untilWall = prefs.getLong("w_$key", 0L)
        if (untilWall == 0L) return 0L
        val wallLeft = untilWall - time.wallMillis()
        val sameBoot = prefs.getLong("b_$key", Long.MIN_VALUE) == time.bootId()
        val elapsedLeft = if (sameBoot) prefs.getLong("e_$key", 0L) - time.elapsedMillis() else 0L
        return maxOf(wallLeft, elapsedLeft, 0L)
    }

    companion object {
        const val FREE_ATTEMPTS = 4
        private val STEPS_MILLIS = longArrayOf(30_000L, 60_000L, 120_000L, 300_000L, 900_000L)

        /** Delay applied by the [failed]-th consecutive failure (0 while still free). */
        fun delayFor(failed: Int): Long {
            if (failed <= FREE_ATTEMPTS) return 0L
            return STEPS_MILLIS[(failed - FREE_ATTEMPTS - 1).coerceAtMost(STEPS_MILLIS.size - 1)]
        }

        /** Subject for a sign-in phone number (already normalised by the caller). */
        fun phoneSubject(normalizedPhone: String): String = "phone:$normalizedPhone"

        /** Subject for one employee's quick PIN. */
        fun pinSubject(staffId: Long): String = "pin:$staffId"

        private fun key(subject: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(subject.toByteArray())
            return digest.joinToString("") { "%02x".format(it) }.take(32)
        }
    }
}
