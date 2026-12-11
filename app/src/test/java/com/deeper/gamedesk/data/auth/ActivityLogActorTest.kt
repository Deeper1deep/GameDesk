package com.deeper.gamedesk.data.auth

import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.ExpenseDraft
import com.deeper.gamedesk.data.repo.ExpenseRepository
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.failureReason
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

/** Audit attribution: staff mode carries the actor, legacy stays actorless. */
@RunWith(RobolectricTestRunner::class)
class ActivityLogActorTest {

    private lateinit var h: StaffHarness

    @Before
    fun setUp() {
        h = StaffHarness()
    }

    @After
    fun tearDown() = h.close()

    @Test
    fun legacyEntriesHaveNullActor() = runBlocking {
        val expenses = ExpenseRepository(h.db, h.time, h.audit, h.auth)
        expenses.add(ExpenseDraft(ExpenseCategory.RENT, 5_000, null)).value()
        val entry = h.db.auditDao().all().single { it.action == AuditAction.EXPENSE_ADDED }
        assertNull(entry.actorStaffId)
    }

    @Test
    fun staffModeEntriesCarryTheActor() = runBlocking {
        val ownerId = h.activateAndSignInOwner()
        val expenses = ExpenseRepository(h.db, h.time, h.audit, h.auth)
        expenses.add(ExpenseDraft(ExpenseCategory.RENT, 5_000, null)).value()
        val entry = h.db.auditDao().all().single { it.action == AuditAction.EXPENSE_ADDED }
        assertEquals(ownerId, entry.actorStaffId)
        // Sign-in itself is attributed to the staff member who signed in.
        val signIn = h.db.auditDao().all().single { it.action == AuditAction.STAFF_SIGNED_IN }
        assertEquals(ownerId, signIn.actorStaffId)
    }

    @Test
    fun unauthorizedAttemptWritesNoSuccessEntry() = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.signIn(StaffHarness.CASHIER_PHONE)
        val before = h.db.auditDao().all().size
        val expenses = ExpenseRepository(h.db, h.time, h.audit, h.auth)
        val outcome = expenses.add(ExpenseDraft(ExpenseCategory.RENT, 5_000, null))
        assertEquals(FailReason.UNAUTHORIZED, outcome.failureReason())
        assertEquals(before, h.db.auditDao().all().size)
        assertTrue(h.db.auditDao().all().none { it.action == AuditAction.EXPENSE_ADDED })
    }

    @Test
    fun actorlessHistoryAndDeactivatedStaffStayReadable() = runBlocking {
        // A pre-v9 style entry: no actor.
        h.audit.log(AuditAction.SESSION_FINISHED, "session", 1, "total=2000")
        val ownerId = h.activateAndSignInOwner()
        val cashierId = h.createStaff(
            "كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE,
        )
        h.signIn(StaffHarness.CASHIER_PHONE)
        h.authentication.signIn(StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE).value()
        h.staff.deactivate(cashierId).value()
        val entries = h.db.auditDao().all()
        assertNull(entries.single { it.action == AuditAction.SESSION_FINISHED }.actorStaffId)
        // The deactivated cashier's sign-in is still attributed and resolvable.
        val cashierSignIn = entries.single {
            it.action == AuditAction.STAFF_SIGNED_IN && it.actorStaffId == cashierId
        }
        assertNotNull(cashierSignIn)
        assertEquals("كاشير", h.staff.get(cashierId)!!.name)
        assertTrue(ownerId > 0)
    }

    @Test
    fun staffLifecycleActionsAreAuditedWithActor() = runBlocking {
        val ownerId = h.activateAndSignInOwner()
        val cashierId = h.createStaff(
            "كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE,
        )
        h.staff.resetPasscode(cashierId, "999888").value()
        h.staff.deactivate(cashierId).value()
        h.staff.reactivate(cashierId).value()
        val actions = h.db.auditDao().all()
            .filter { it.entityType == "staff" && it.entityId == cashierId }
            .map { it.action }
        assertTrue(AuditAction.STAFF_CREATED in actions)
        assertTrue(AuditAction.STAFF_CREDENTIAL_RESET in actions)
        assertTrue(AuditAction.STAFF_DEACTIVATED in actions)
        assertTrue(AuditAction.STAFF_REACTIVATED in actions)
        assertTrue(
            h.db.auditDao().all()
                .filter { it.entityType == "staff" && it.entityId == cashierId }
                .all { it.actorStaffId == ownerId },
        )
    }
}
