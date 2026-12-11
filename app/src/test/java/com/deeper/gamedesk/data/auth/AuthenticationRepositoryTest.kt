package com.deeper.gamedesk.data.auth

import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.failureReason
import com.deeper.gamedesk.testutil.value
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Activation, sign-in/out, cold start and owner recovery. */
@RunWith(RobolectricTestRunner::class)
class AuthenticationRepositoryTest {

    private lateinit var h: StaffHarness

    @Before
    fun setUp() {
        h = StaffHarness()
    }

    @After
    fun tearDown() = h.close()

    @Test
    fun legacyModeIsTheDefault() = runBlocking {
        assertEquals(AuthenticationMode.LEGACY_PIN, h.auth.mode())
        assertFalse(h.auth.state.value.isSignedIn)
        // Sign-in is not a thing in legacy mode.
        assertEquals(
            FailReason.INVALID_STATE,
            h.authentication.signIn(StaffHarness.OWNER_PHONE, "123456").failureReason(),
        )
    }

    @Test
    fun activationCreatesOwnerFlipsModeAndRequiresSignIn() = runBlocking {
        h.settings.setPin(null, StaffHarness.OWNER_PIN).value()
        val ownerId = h.authentication.activate(
            StaffHarness.OWNER_PIN, "المالك", StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE,
        ).value()
        assertEquals(AuthenticationMode.STAFF_ACCOUNTS, h.auth.mode())
        val owner = h.staff.get(ownerId)!!
        assertEquals(StaffHarness.OWNER_ROLE, owner.roleId)
        assertTrue(owner.isActive)
        // No session is started by activation itself.
        assertFalse(h.auth.state.value.isSignedIn)
        h.authentication.signIn(StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE).value()
        assertTrue(h.auth.state.value.isSignedIn)
        assertEquals(ownerId, h.auth.state.value.staffId)
    }

    @Test
    fun activationWithWrongPinIsRejectedAndModeUnchanged() = runBlocking {
        h.settings.setPin(null, StaffHarness.OWNER_PIN).value()
        val outcome = h.authentication.activate(
            "9999", "المالك", StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE,
        )
        assertEquals(FailReason.WRONG_PIN, outcome.failureReason())
        assertEquals(AuthenticationMode.LEGACY_PIN, h.auth.mode())
        assertTrue(h.staff.observeAll().first().isEmpty())
    }

    @Test
    fun activationWithoutAnyPinStillWorks() = runBlocking {
        val ownerId = h.authentication.activate(
            null, "المالك", StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE,
        ).value()
        assertEquals(AuthenticationMode.STAFF_ACCOUNTS, h.auth.mode())
        assertNotNull(h.staff.get(ownerId))
    }

    @Test
    fun signInWrongPasscodeAndUnknownPhoneAreIndistinguishable() = runBlocking {
        h.activateAndSignInOwner()
        h.authentication.signOut().value()
        assertEquals(
            FailReason.INVALID_CREDENTIALS,
            h.authentication.signIn(StaffHarness.OWNER_PHONE, "000000").failureReason(),
        )
        assertEquals(
            FailReason.INVALID_CREDENTIALS,
            h.authentication.signIn("01999999999", StaffHarness.OWNER_PASSCODE).failureReason(),
        )
        assertFalse(h.auth.state.value.isSignedIn)
    }

    @Test
    fun inactiveAccountIsRejectedAfterCorrectPasscode() = runBlocking {
        h.activateAndSignInOwner()
        val cashierId = h.createStaff(
            "كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE,
        )
        h.staff.deactivate(cashierId).value()
        h.authentication.signOut().value()
        assertEquals(
            FailReason.INACTIVE_ACCOUNT,
            h.authentication.signIn(StaffHarness.CASHIER_PHONE, StaffHarness.STAFF_PASSCODE)
                .failureReason(),
        )
        // Wrong passcode on the same inactive account stays generic.
        assertEquals(
            FailReason.INVALID_CREDENTIALS,
            h.authentication.signIn(StaffHarness.CASHIER_PHONE, "000000").failureReason(),
        )
    }

    @Test
    fun logoutEndsSessionAndClearsState() = runBlocking {
        h.activateAndSignInOwner()
        h.authentication.signOut().value()
        assertFalse(h.auth.state.value.isSignedIn)
        val sessions = h.db.staffSessionDao().all()
        assertEquals(1, sessions.size)
        assertEquals(SessionEndReason.LOGOUT.name, sessions.single().endReason)
        assertNotNull(sessions.single().endedAt)
    }

    @Test
    fun coldStartEndsStaleSessionWithAppRestart() = runBlocking {
        h.activateAndSignInOwner()
        // Simulate process death: a fresh provider over the same database.
        val restartedAuth = AuthSessionProvider(h.db)
        val restarted = AuthenticationRepository(
            h.db, h.time, h.audit, h.credentials, h.settings, restartedAuth,
        )
        restarted.onColdStart()
        assertFalse(restartedAuth.state.value.isSignedIn)
        assertEquals(AuthenticationMode.STAFF_ACCOUNTS, restartedAuth.state.value.mode)
        val session = h.db.staffSessionDao().all().single()
        assertEquals(SessionEndReason.APP_RESTART.name, session.endReason)
        assertNotNull(session.endedAt)
    }

    @Test
    fun secondSignInReplacesTheFirstSession() = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.signIn(StaffHarness.CASHIER_PHONE)
        val sessions = h.db.staffSessionDao().all()
        assertEquals(2, sessions.size)
        assertEquals(1, sessions.count { it.endedAt == null })
        assertEquals(
            SessionEndReason.SESSION_REPLACED.name,
            sessions.first { it.endedAt != null }.endReason,
        )
    }

    @Test
    fun recoveryWithPinResetsOwnerPasscode() = runBlocking {
        h.activateAndSignInOwner()
        h.authentication.signOut().value()
        h.authentication.recoverOwner(
            StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PIN, "112233",
        ).value()
        // Old passcode dead, new one signs in.
        assertEquals(
            FailReason.INVALID_CREDENTIALS,
            h.authentication.signIn(StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE)
                .failureReason(),
        )
        h.authentication.signIn(StaffHarness.OWNER_PHONE, "112233").value()
        assertTrue(h.auth.state.value.isSignedIn)
    }

    @Test
    fun recoveryWithWrongPinIsRejected() = runBlocking {
        h.activateAndSignInOwner()
        h.authentication.signOut().value()
        assertEquals(
            FailReason.WRONG_PIN,
            h.authentication.recoverOwner(StaffHarness.OWNER_PHONE, "9999", "112233")
                .failureReason(),
        )
        h.authentication.signIn(StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE).value()
    }

    @Test
    fun recoveryCannotElevateANonOwner() = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.authentication.signOut().value()
        assertEquals(
            FailReason.INVALID_CREDENTIALS,
            h.authentication.recoverOwner(
                StaffHarness.CASHIER_PHONE, StaffHarness.OWNER_PIN, "112233",
            ).failureReason(),
        )
    }

    @Test
    fun signInSetsLastSignedInAt() = runBlocking {
        val ownerId = h.activateAndSignInOwner()
        assertEquals(h.time.wall, h.staff.get(ownerId)!!.lastSignedInAt)
    }
}
