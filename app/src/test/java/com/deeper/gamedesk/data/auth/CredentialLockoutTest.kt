package com.deeper.gamedesk.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.testutil.FakeTimeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The employee-credential throttle: progressive, persistent, per subject, clock-tamper resistant. */
@RunWith(RobolectricTestRunner::class)
class CredentialLockoutTest {

    private lateinit var prefs: SharedPreferences
    private lateinit var time: FakeTimeSource
    private lateinit var lockout: CredentialLockout
    private val subject = CredentialLockout.phoneSubject("01001234567")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = context.getSharedPreferences("test_credential_lockout", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        time = FakeTimeSource()
        lockout = CredentialLockout(prefs, time)
    }

    @Test
    fun delaysGrowThenCap() {
        assertEquals(0L, CredentialLockout.delayFor(4))
        assertEquals(30_000L, CredentialLockout.delayFor(5))
        assertEquals(60_000L, CredentialLockout.delayFor(6))
        assertEquals(120_000L, CredentialLockout.delayFor(7))
        assertEquals(300_000L, CredentialLockout.delayFor(8))
        assertEquals(900_000L, CredentialLockout.delayFor(9))
        assertEquals(900_000L, CredentialLockout.delayFor(50))
    }

    @Test
    fun fourFailuresAreFreeTheFifthLocksForThirtySeconds() {
        repeat(4) { assertFalse(lockout.recordFailure(subject).isLocked) }
        val fifth = lockout.recordFailure(subject)
        assertTrue(fifth.isLocked)
        assertEquals(30_000L, fifth.remainingMillis)
        time.advanceMillis(29_999L)
        assertTrue(lockout.isLocked(subject))
        time.advanceMillis(1L)
        assertFalse(lockout.isLocked(subject))
    }

    @Test
    fun counterIsNotResetWhenALockoutExpires() {
        repeat(5) { lockout.recordFailure(subject) }
        time.advanceMillis(30_000L)
        // One more wrong guess after the wait gets a LONGER lockout, not five fresh attempts.
        val sixth = lockout.recordFailure(subject)
        assertEquals(6, sixth.failedAttempts)
        assertEquals(60_000L, sixth.remainingMillis)
    }

    @Test
    fun failureWhileLockedIsIgnoredAndDoesNotExtend() {
        repeat(5) { lockout.recordFailure(subject) }
        time.advanceMillis(10_000L)
        val during = lockout.recordFailure(subject)
        assertEquals(5, during.failedAttempts)
        assertEquals(20_000L, during.remainingMillis)
    }

    @Test
    fun stateSurvivesProcessDeath() {
        repeat(5) { lockout.recordFailure(subject) }
        val afterRestart = CredentialLockout(prefs, time)
        assertTrue(afterRestart.isLocked(subject))
        assertEquals(5, afterRestart.state(subject).failedAttempts)
    }

    @Test
    fun settingTheWallClockBackDoesNotShortenTheLockout() {
        repeat(5) { lockout.recordFailure(subject) }
        time.wall -= 3_600_000L
        assertTrue(lockout.isLocked(subject))
    }

    @Test
    fun afterRebootTheWallDeadlineStillApplies() {
        repeat(5) { lockout.recordFailure(subject) }
        time.boot = 2L
        time.elapsed = 1_000L
        assertTrue(lockout.isLocked(subject))
        time.wall += 30_000L
        assertFalse(lockout.isLocked(subject))
    }

    @Test
    fun successClearsOnlyThatSubject() {
        val other = CredentialLockout.phoneSubject("01112345678")
        repeat(5) { lockout.recordFailure(subject) }
        repeat(2) { lockout.recordFailure(other) }
        lockout.recordSuccess(subject)
        assertEquals(0, lockout.state(subject).failedAttempts)
        assertFalse(lockout.isLocked(subject))
        assertEquals(2, lockout.state(other).failedAttempts)
    }

    @Test
    fun subjectsAreIndependentAndPhonesAreNotStoredInTheClear() {
        val other = CredentialLockout.phoneSubject("01112345678")
        repeat(5) { lockout.recordFailure(subject) }
        assertFalse(lockout.isLocked(other))
        assertTrue(prefs.all.keys.none { it.contains("01001234567") })
        assertTrue(prefs.all.values.none { it.toString().contains("01001234567") })
    }
}
