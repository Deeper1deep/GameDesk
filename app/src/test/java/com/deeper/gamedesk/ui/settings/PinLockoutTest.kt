package com.deeper.gamedesk.ui.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.auth.PinLockout
import com.deeper.gamedesk.testutil.FakeTimeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The lock-screen throttle (C1): 5 wrong PINs lock the app for 15 minutes, the state
 * survives a new instance (process death), and a correct PIN clears it.
 */
@RunWith(RobolectricTestRunner::class)
class PinLockoutTest {

    private lateinit var prefs: SharedPreferences
    private lateinit var time: FakeTimeSource
    private lateinit var lockout: PinLockout

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = context.getSharedPreferences("test_pin_lockout", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        time = FakeTimeSource()
        lockout = PinLockout(prefs, time)
    }

    @Test
    fun fourFailuresDoNotLockButTheFifthDoes() {
        repeat(4) {
            val state = lockout.recordFailure()
            assertFalse(state.isLocked(time.wallMillis()))
            assertEquals(it + 1, state.failedAttempts)
        }
        val locked = lockout.recordFailure()
        assertTrue(locked.isLocked(time.wallMillis()))
        assertEquals(15L, locked.remainingMinutes(time.wallMillis()))
        assertTrue(lockout.isLocked())
    }

    @Test
    fun lockoutLastsFifteenMinutes() {
        repeat(5) { lockout.recordFailure() }
        time.advanceMinutes(14)
        assertTrue(lockout.isLocked())
        time.advanceMinutes(1)
        assertFalse(lockout.isLocked())
    }

    @Test
    fun successClearsTheCounter() {
        repeat(4) { lockout.recordFailure() }
        val cleared = lockout.recordSuccess()
        assertEquals(0, cleared.failedAttempts)
        assertFalse(cleared.isLocked(time.wallMillis()))
        assertFalse(lockout.isLocked())
        // One fresh failure after a success counts from zero again.
        assertEquals(1, lockout.recordFailure().failedAttempts)
    }

    @Test
    fun failuresDuringALockoutDoNotExtendIt() {
        repeat(5) { lockout.recordFailure() }
        val until = lockout.state().lockedUntilWall
        repeat(3) { lockout.recordFailure() }
        assertEquals(until, lockout.state().lockedUntilWall)
        time.advanceMinutes(15)
        assertFalse(lockout.isLocked())
    }

    @Test
    fun lockoutSurvivesANewInstance() {
        repeat(5) { lockout.recordFailure() }
        // A fresh object over the same preferences (as after a process restart) still sees it.
        val restarted = PinLockout(prefs, time)
        assertTrue(restarted.isLocked())
        assertEquals(15L, restarted.state().remainingMinutes(time.wallMillis()))
    }
}
