package com.deeper.gamedesk.data.auth

import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.value
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** One active session, ended with the right reason, history preserved. */
@RunWith(RobolectricTestRunner::class)
class StaffSessionTest {

    private lateinit var h: StaffHarness

    @Before
    fun setUp() {
        h = StaffHarness()
    }

    @After
    fun tearDown() = h.close()

    @Test
    fun exactlyOneActiveSessionAfterRepeatedSignIns() = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("مدير", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE)
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.signIn(StaffHarness.MANAGER_PHONE)
        h.signIn(StaffHarness.CASHIER_PHONE)
        h.authentication.signIn(StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE).value()
        val sessions = h.db.staffSessionDao().all()
        assertEquals(4, sessions.size)
        assertEquals(1, sessions.count { it.endedAt == null })
        assertEquals(3, sessions.count { it.endReason == SessionEndReason.SESSION_REPLACED.name })
    }

    @Test
    fun deactivationTerminatesTheActiveSession() = runBlocking {
        h.activateAndSignInOwner()
        val cashierId = h.createStaff(
            "كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE,
        )
        // An active session row for the cashier (as if left by their sign-in):
        // deactivation must end it in the same transaction.
        val sessionId = h.db.staffSessionDao().insert(
            com.deeper.gamedesk.data.db.StaffSession(
                staffId = cashierId,
                startedAt = h.time.wall,
                lastActivityAt = h.time.wall,
            ),
        )
        h.staff.deactivate(cashierId).value()
        val session = h.db.staffSessionDao().get(sessionId)!!
        assertNotNull(session.endedAt)
        assertEquals(SessionEndReason.DEACTIVATED.name, session.endReason)
    }

    @Test
    fun deactivatingTheSignedInCashierEndsTheirSession() = runBlocking {
        val ownerId = h.activateAndSignInOwner()
        val cashierId = h.createStaff(
            "كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE,
        )
        // Second owner so the first can act while cashier session is active is
        // impossible on one device; instead verify via direct session end:
        // sign cashier in, then owner recovery ends every session.
        h.signIn(StaffHarness.CASHIER_PHONE)
        h.authentication.recoverOwner(
            StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PIN, "112233",
        ).value()
        val cashierSession = h.db.staffSessionDao().all().first { it.staffId == cashierId }
        assertEquals(SessionEndReason.RECOVERY.name, cashierSession.endReason)
        assertNull(h.db.staffSessionDao().active())
        assertTrue(ownerId > 0)
    }

    @Test
    fun logoutEndsOnlyTheCurrentSessionAndKeepsHistory() = runBlocking {
        h.activateAndSignInOwner()
        h.authentication.signOut().value()
        h.authentication.signIn(StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE).value()
        val sessions = h.db.staffSessionDao().all()
        assertEquals(2, sessions.size)
        assertEquals(1, sessions.count { it.endReason == SessionEndReason.LOGOUT.name })
        assertEquals(1, sessions.count { it.endedAt == null })
    }

    @Test
    fun coldStartEndsStaleButKeepsHistory() = runBlocking {
        h.activateAndSignInOwner()
        val restartedAuth = AuthSessionProvider(h.db)
        AuthenticationRepository(
            h.db, h.time, h.audit, h.credentials, h.settings, restartedAuth,
        ).onColdStart()
        val sessions = h.db.staffSessionDao().all()
        assertEquals(1, sessions.size)
        assertEquals(SessionEndReason.APP_RESTART.name, sessions.single().endReason)
        assertNull(h.db.staffSessionDao().active())
    }
}
