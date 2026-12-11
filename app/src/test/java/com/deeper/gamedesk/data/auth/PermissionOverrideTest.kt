package com.deeper.gamedesk.data.auth

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.backup.BackupRepository
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.SaleLine
import com.deeper.gamedesk.data.repo.SalesRepository
import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.failureReason
import com.deeper.gamedesk.testutil.value
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Permission defaults + per-employee overrides (amendment): the resolver is
 * override, else role row, else denied, read from the database on every
 * decision. Real repository calls throughout — a grant is only real if the
 * protected operation actually runs.
 */
@RunWith(RobolectricTestRunner::class)
class PermissionOverrideTest {

    private lateinit var h: StaffHarness
    private lateinit var sales: SalesRepository
    private lateinit var backup: BackupRepository

    @Before
    fun setUp() {
        h = StaffHarness()
        sales = SalesRepository(h.db, h.time, h.audit, h.auth)
        backup = BackupRepository(h.db, h.time, h.audit, h.auth)
    }

    @After
    fun tearDown() = h.close()

    private suspend fun seedProduct(): Long =
        h.db.productDao().insert(
            Product(name = "بيبسي", category = "مشروبات", priceMinor = 1_000, stockQty = 50),
        )

    private suspend fun signInOwner() =
        h.authentication.signIn(StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE).value()

    @Test
    fun overrideGrantsWhatTheRoleDenies() = runBlocking {
        h.activateAndSignInOwner()
        val productId = seedProduct()
        val cashierId = h.createStaff(
            "كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE,
        )
        // Cashier role denies discounts; the override grants this cashier one.
        h.staff.setStaffOverride(cashierId, AppPermission.APPLY_DISCOUNT, true).value()
        h.signIn(StaffHarness.CASHIER_PHONE)
        sales.sell(listOf(SaleLine(productId, 1)), null, Money(100)).value()
        // Other sensitive permissions stay denied: the override is one cell.
        assertEquals(
            FailReason.UNAUTHORIZED,
            sales.voidSale(1L).failureReason(),
        )
    }

    @Test
    fun overrideRemovesWhatTheRoleGrants(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val productId = seedProduct()
        val saleId = sales.sell(listOf(SaleLine(productId, 1)), null).value().saleId
        val managerId = h.createStaff(
            "مدير", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE,
        )
        // Manager role grants voiding; the override takes it from this manager.
        h.staff.setStaffOverride(managerId, AppPermission.VOID_SALE, false).value()
        h.signIn(StaffHarness.MANAGER_PHONE)
        assertEquals(FailReason.UNAUTHORIZED, sales.voidSale(saleId).failureReason())
        // Sale untouched, and a different manager permission still works.
        assertEquals(1, h.db.backupDao().allSales().size)
        sales.sell(listOf(SaleLine(productId, 1)), null, Money(100)).value()
    }

    @Test
    fun noOverrideFallsBackToTheRoleRow() = runBlocking {
        h.activateAndSignInOwner()
        val productId = seedProduct()
        val cashierId = h.createStaff(
            "كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE,
        )
        h.createStaff("مدير", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE)
        // Grant then clear: after clearing, the cashier role default decides again.
        h.staff.setStaffOverride(cashierId, AppPermission.APPLY_DISCOUNT, true).value()
        h.staff.clearStaffOverride(cashierId, AppPermission.APPLY_DISCOUNT).value()
        h.signIn(StaffHarness.CASHIER_PHONE)
        assertEquals(
            FailReason.UNAUTHORIZED,
            sales.sell(listOf(SaleLine(productId, 1)), null, Money(100)).failureReason(),
        )
        // Manager with no override at all: the role grant applies.
        h.signIn(StaffHarness.MANAGER_PHONE)
        sales.sell(listOf(SaleLine(productId, 1)), null, Money(100)).value()
        // Reset-all also falls back to the role.
        signInOwner()
        h.staff.setStaffOverride(cashierId, AppPermission.APPLY_DISCOUNT, true).value()
        h.staff.clearStaffOverrides(cashierId).value()
        h.signIn(StaffHarness.CASHIER_PHONE)
        assertEquals(
            FailReason.UNAUTHORIZED,
            sales.sell(listOf(SaleLine(productId, 1)), null, Money(100)).failureReason(),
        )
    }

    @Test
    fun missingRoleRowWithNoOverrideIsDenied() = runBlocking {
        h.activateAndSignInOwner()
        val productId = seedProduct()
        val saleId = sales.sell(listOf(SaleLine(productId, 1)), null).value().saleId
        h.createStaff("مدير", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE)
        // Delete the manager VOID_SALE cell entirely: missing means denied.
        h.db.openHelper.writableDatabase.execSQL(
            "DELETE FROM role_permissions WHERE roleId = ${StaffHarness.MANAGER_ROLE} " +
                "AND permissionId = 'VOID_SALE'",
        )
        h.signIn(StaffHarness.MANAGER_PHONE)
        assertEquals(FailReason.UNAUTHORIZED, sales.voidSale(saleId).failureReason())
    }

    @Test
    fun lastOwnerCannotLoseManageStaff() = runBlocking {
        val ownerId = h.activateAndSignInOwner()
        // The only active owner cannot be denied MANAGE_STAFF by override.
        assertEquals(
            FailReason.LAST_OWNER_MANAGE_STAFF,
            h.staff.setStaffOverride(ownerId, AppPermission.MANAGE_STAFF, false)
                .failureReason(),
        )
        // Nothing was written: the owner still manages staff.
        assertTrue(h.auth.isAllowed(AppPermission.MANAGE_STAFF))
        assertTrue(h.db.staffPermissionOverrideDao().all().isEmpty())

        // With a second active owner holding it, denying the first is allowed…
        val secondOwnerId = h.createStaff(
            "مالك ثانٍ", "01334567890", StaffHarness.OWNER_ROLE,
        )
        h.staff.setStaffOverride(ownerId, AppPermission.MANAGE_STAFF, false).value()
        // …but now the second owner is the last holder and cannot lose it.
        // (Sign in as them: the first owner no longer holds MANAGE_STAFF.)
        h.signIn("01334567890")
        assertEquals(
            FailReason.LAST_OWNER_MANAGE_STAFF,
            h.staff.setStaffOverride(secondOwnerId, AppPermission.MANAGE_STAFF, false)
                .failureReason(),
        )
        // Owner role defaults are not editable at all.
        assertEquals(
            FailReason.INVALID_STATE,
            h.staff.setRolePermission(
                StaffHarness.OWNER_ROLE, AppPermission.MANAGE_STAFF, false,
            ).failureReason(),
        )
    }

    @Test
    fun nextDecisionReflectsTheChangeImmediately() = runBlocking {
        h.activateAndSignInOwner()
        val productId = seedProduct()
        val managerId = h.createStaff(
            "مدير", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE,
        )
        // Give the manager staff management so they can edit overrides in-session.
        h.staff.setStaffOverride(managerId, AppPermission.MANAGE_STAFF, true).value()
        h.signIn(StaffHarness.MANAGER_PHONE)
        // Role grants discounts: allowed.
        sales.sell(listOf(SaleLine(productId, 1)), null, Money(100)).value()
        // Deny by override: the very next decision, same session, refuses.
        h.staff.setStaffOverride(managerId, AppPermission.APPLY_DISCOUNT, false).value()
        assertEquals(
            FailReason.UNAUTHORIZED,
            sales.sell(listOf(SaleLine(productId, 1)), null, Money(100)).failureReason(),
        )
        assertFalse(AppPermission.APPLY_DISCOUNT in h.auth.state.value.permissions)
        // Clear it: allowed again at once, and the UI snapshot follows.
        h.staff.clearStaffOverride(managerId, AppPermission.APPLY_DISCOUNT).value()
        sales.sell(listOf(SaleLine(productId, 1)), null, Money(100)).value()
        assertTrue(AppPermission.APPLY_DISCOUNT in h.auth.state.value.permissions)
        // A role-default change is likewise immediate for the next decision.
        h.staff.setRolePermission(
            StaffHarness.MANAGER_ROLE, AppPermission.APPLY_DISCOUNT, false,
        ).value()
        assertEquals(
            FailReason.UNAUTHORIZED,
            sales.sell(listOf(SaleLine(productId, 1)), null, Money(100)).failureReason(),
        )
    }

    @Test
    fun overridesSurviveBackupRoundTrip() = runBlocking {
        h.activateAndSignInOwner()
        val cashierId = h.createStaff(
            "كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE,
        )
        h.staff.setStaffOverride(cashierId, AppPermission.APPLY_DISCOUNT, true).value()
        h.staff.setStaffOverride(cashierId, AppPermission.VIEW_REPORTS, false).value()
        // A role-default edit travels too.
        h.staff.setRolePermission(
            StaffHarness.CASHIER_ROLE, AppPermission.RECORD_EXPENSE, true,
        ).value()

        val out = ByteArrayOutputStream()
        backup.exportTo(out).value()
        val json = out.toString(Charsets.UTF_8.name())
        // Assert on the parsed document, not substrings: a six-digit passcode
        // can occur inside a timestamp or the checksum by chance.
        val root = JSONObject(json)
        assertTrue(root.has("staffPermissionOverrides"))
        assertEquals(2, root.getJSONArray("staffPermissionOverrides").length())
        val staffArray = root.getJSONArray("staff")
        assertTrue(staffArray.length() > 0)
        for (i in 0 until staffArray.length()) {
            val member = staffArray.getJSONObject(i)
            assertFalse(member.has("credentialSalt"))
            assertFalse(member.has("credentialHash"))
            val keys = member.keys()
            while (keys.hasNext()) {
                val value = member.opt(keys.next())?.toString()
                assertFalse(value == StaffHarness.OWNER_PASSCODE)
                assertFalse(value == StaffHarness.STAFF_PASSCODE)
            }
        }

        backup.importJson(json).value()
        val restored = h.db.staffPermissionOverrideDao().all()
            .associate { it.permissionId to it.isGranted }
        assertEquals(
            mapOf("APPLY_DISCOUNT" to true, "VIEW_REPORTS" to false),
            restored,
        )
        assertTrue(restored.keys.isNotEmpty())
        assertEquals(
            true,
            h.db.rolePermissionDao().isGranted(
                StaffHarness.CASHIER_ROLE, AppPermission.RECORD_EXPENSE.name,
            ),
        )
        // Imported staff still arrive credential-less.
        assertEquals(
            CredentialService.NO_CREDENTIAL_VERSION,
            h.staff.get(cashierId)!!.credentialVersion,
        )
    }
}
