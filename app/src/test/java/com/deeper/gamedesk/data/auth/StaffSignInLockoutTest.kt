package com.deeper.gamedesk.data.auth

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.failureReason
import com.deeper.gamedesk.testutil.value
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Staff sign-in under the persistent lockout, through the real AuthenticationRepository. */
@RunWith(RobolectricTestRunner::class)
class StaffSignInLockoutTest {

    private lateinit var h: StaffHarness
    private lateinit var lockout: CredentialLockout
    private lateinit var repo: AuthenticationRepository
    private val prefsName = "test_staff_signin_lockout"

    private fun newRepo(): AuthenticationRepository {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        lockout = CredentialLockout(prefs, h.time)
        return AuthenticationRepository(
            h.db, h.time, h.audit, h.credentials, h.settings, h.auth, null, null, lockout,
        )
    }

    @Before
    fun setUp(): Unit = runBlocking {
        ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        h = StaffHarness()
        h.activateAndSignInOwner()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.createStaff("مدير", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE)
        h.authentication.signOut().value()
        repo = newRepo()
    }

    @After
    fun tearDown() = h.close()

    private suspend fun wrong(phone: String, times: Int) =
        repeat(times) {
            assertEquals(FailReason.INVALID_CREDENTIALS, repo.signIn(phone, "000000").failureReason())
        }

    @Test
    fun fifthWrongPasscodeLocksAndEvenTheCorrectOneIsRefused(): Unit = runBlocking {
        wrong(StaffHarness.CASHIER_PHONE, 4)
        assertEquals(
            FailReason.INVALID_CREDENTIALS,
            repo.signIn(StaffHarness.CASHIER_PHONE, "000000").failureReason(),
        )
        assertEquals(
            FailReason.LOCKED_OUT,
            repo.signIn(StaffHarness.CASHIER_PHONE, StaffHarness.STAFF_PASSCODE).failureReason(),
        )
        assertTrue(repo.signInLockoutRemainingMillis(StaffHarness.CASHIER_PHONE) > 0L)
        assertEquals(false, h.auth.state.value.isSignedIn)
    }

    @Test
    fun correctPasscodeWorksAfterTheLockoutAndClearsTheCounter(): Unit = runBlocking {
        wrong(StaffHarness.CASHIER_PHONE, 5)
        h.time.advanceMillis(30_000L)
        repo.signIn(StaffHarness.CASHIER_PHONE, StaffHarness.STAFF_PASSCODE).value()
        assertEquals(0, lockout.state(CredentialLockout.phoneSubject(
            com.deeper.gamedesk.data.auth.PhoneNumbers.normalize(StaffHarness.CASHIER_PHONE),
        )).failedAttempts)
    }

    @Test
    fun unknownPhoneIsThrottledExactlyLikeARegisteredOne(): Unit = runBlocking {
        val unknown = "01555555555"
        wrong(unknown, 4)
        repo.signIn(unknown, "000000")
        assertEquals(FailReason.LOCKED_OUT, repo.signIn(unknown, "000000").failureReason())
    }

    @Test
    fun anotherEmployeeIsNotAffected(): Unit = runBlocking {
        wrong(StaffHarness.CASHIER_PHONE, 5)
        repo.signIn(StaffHarness.MANAGER_PHONE, StaffHarness.STAFF_PASSCODE).value()
    }

    @Test
    fun lockoutSurvivesRestartingTheApp(): Unit = runBlocking {
        wrong(StaffHarness.CASHIER_PHONE, 5)
        val restarted = newRepo()
        assertEquals(
            FailReason.LOCKED_OUT,
            restarted.signIn(StaffHarness.CASHIER_PHONE, StaffHarness.STAFF_PASSCODE).failureReason(),
        )
    }
}
