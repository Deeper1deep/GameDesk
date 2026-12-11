package com.deeper.gamedesk.data.auth

import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.StaffDraft
import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.failureReason
import com.deeper.gamedesk.testutil.value
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Staff account management: validation, uniqueness, last-owner guard, history. */
@RunWith(RobolectricTestRunner::class)
class StaffRepositoryTest {

    private lateinit var h: StaffHarness

    @Before
    fun setUp() {
        h = StaffHarness()
    }

    @After
    fun tearDown() = h.close()

    @Test
    fun createValidStaffStoresNormalizedPhoneAndNoPlaintext() = runBlocking {
        h.activateAndSignInOwner()
        val id = h.createStaff("كاشير", "+20 122-345-6789", StaffHarness.CASHIER_ROLE)
        val stored = h.staff.get(id)
        assertNotNull(stored)
        assertEquals("01223456789", stored!!.normalizedPhone)
        assertTrue(stored.isActive)
        assertEquals(CredentialService.CURRENT_VERSION, stored.credentialVersion)
        assertFalse(stored.credentialHash.contentEquals(StaffHarness.STAFF_PASSCODE.toByteArray()))
        assertTrue(
            h.credentials.verify(
                StaffHarness.STAFF_PASSCODE,
                stored.credentialSalt, stored.credentialHash, stored.credentialVersion,
            ),
        )
    }

    @Test
    fun blankNameIsRejected() = runBlocking {
        h.activateAndSignInOwner()
        val outcome = h.staff.create(
            StaffDraft("  ", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE), "123456",
        )
        assertEquals(FailReason.INVALID_INPUT, outcome.failureReason())
    }

    @Test
    fun invalidPhoneIsRejected() = runBlocking {
        h.activateAndSignInOwner()
        for (phone in listOf("12345", "02012345678", "0100123456", "abcdefghijk")) {
            val outcome = h.staff.create(StaffDraft("موظف", phone, StaffHarness.CASHIER_ROLE), "123456")
            assertEquals(phone, FailReason.INVALID_PHONE, outcome.failureReason())
        }
    }

    @Test
    fun duplicateNormalizedPhoneIsRejectedIncludingCountryCodeVariant() = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("الأول", "01223456789", StaffHarness.CASHIER_ROLE)
        val same = h.staff.create(
            StaffDraft("الثاني", "01223456789", StaffHarness.MANAGER_ROLE), "123456",
        )
        assertEquals(FailReason.DUPLICATE_PHONE, same.failureReason())
        val international = h.staff.create(
            StaffDraft("الثاني", "+201223456789", StaffHarness.MANAGER_ROLE), "123456",
        )
        assertEquals(FailReason.DUPLICATE_PHONE, international.failureReason())
        val doubleZero = h.staff.create(
            StaffDraft("الثاني", "00201223456789", StaffHarness.MANAGER_ROLE), "123456",
        )
        assertEquals(FailReason.DUPLICATE_PHONE, doubleZero.failureReason())
    }

    @Test
    fun shortOrPhoneEqualPasscodeIsRejected() = runBlocking {
        h.activateAndSignInOwner()
        val short = h.staff.create(
            StaffDraft("موظف", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE), "12345",
        )
        assertEquals(FailReason.INVALID_PASSCODE, short.failureReason())
        val phoneAsPasscode = h.staff.create(
            StaffDraft("موظف", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE),
            StaffHarness.CASHIER_PHONE,
        )
        assertEquals(FailReason.INVALID_PASSCODE, phoneAsPasscode.failureReason())
    }

    @Test
    fun updateChangesNamePhoneAndRole() = runBlocking {
        h.activateAndSignInOwner()
        val id = h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.staff.update(
            id,
            StaffDraft("مدير", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE),
        ).value()
        val stored = h.staff.get(id)!!
        assertEquals("مدير", stored.name)
        assertEquals(StaffHarness.MANAGER_PHONE, stored.normalizedPhone)
        assertEquals(StaffHarness.MANAGER_ROLE, stored.roleId)
    }

    @Test
    fun deactivateAndReactivatePreserveIdentityAndHistory() = runBlocking {
        h.activateAndSignInOwner()
        val id = h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.staff.deactivate(id).value()
        var stored = h.staff.get(id)!!
        assertFalse(stored.isActive)
        assertNotNull(stored.deactivatedAt)
        // The row (and its audit history) survives deactivation.
        assertTrue(h.db.auditDao().all().any { it.entityId == id })
        h.staff.reactivate(id).value()
        stored = h.staff.get(id)!!
        assertTrue(stored.isActive)
        assertNull(stored.deactivatedAt)
        assertEquals(id, stored.id)
    }

    @Test
    fun lastOwnerCannotBeDeactivatedOrDemoted() = runBlocking {
        val ownerId = h.activateAndSignInOwner()
        assertEquals(
            FailReason.LAST_OWNER,
            h.staff.deactivate(ownerId).failureReason(),
        )
        assertEquals(
            FailReason.LAST_OWNER,
            h.staff.update(
                ownerId,
                StaffDraft("المالك", StaffHarness.OWNER_PHONE, StaffHarness.MANAGER_ROLE),
            ).failureReason(),
        )
        assertTrue(h.staff.get(ownerId)!!.isActive)
        assertEquals(StaffHarness.OWNER_ROLE, h.staff.get(ownerId)!!.roleId)
    }

    @Test
    fun secondOwnerAllowsDeactivatingTheFirst() = runBlocking {
        val ownerId = h.activateAndSignInOwner()
        h.createStaff("مالك ثانٍ", "01555555555", StaffHarness.OWNER_ROLE)
        h.staff.deactivate(ownerId).value()
        assertFalse(h.staff.get(ownerId)!!.isActive)
        // Deactivating yourself ends your own in-memory session at once.
        assertFalse(h.auth.state.value.isSignedIn)
    }

    @Test
    fun resetPasscodeInvalidatesOldAndNeverRevealsIt() = runBlocking {
        h.activateAndSignInOwner()
        val id = h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        val before = h.staff.get(id)!!
        h.staff.resetPasscode(id, "999888").value()
        val after = h.staff.get(id)!!
        assertFalse(before.credentialSalt.contentEquals(after.credentialSalt))
        assertFalse(
            h.credentials.verify(
                StaffHarness.STAFF_PASSCODE,
                after.credentialSalt, after.credentialHash, after.credentialVersion,
            ),
        )
        assertTrue(
            h.credentials.verify(
                "999888", after.credentialSalt, after.credentialHash, after.credentialVersion,
            ),
        )
    }

    @Test
    fun seededRolesAreTheThreeBuiltIns() = runBlocking {
        val roles = h.staff.observeRoles().first()
        assertEquals(listOf(1L, 2L, 3L), roles.map { it.id })
        assertEquals(listOf("OWNER", "MANAGER", "CASHIER"), roles.map { it.roleType })
        assertEquals(listOf("المالك", "المدير", "الكاشير"), roles.map { it.name })
    }
}
