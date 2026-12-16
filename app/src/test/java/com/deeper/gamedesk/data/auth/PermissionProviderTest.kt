package com.deeper.gamedesk.data.auth

import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.value
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The seeded matrix, read from the database at check time — never hardcoded role checks. */
@RunWith(RobolectricTestRunner::class)
class PermissionProviderTest {

    private lateinit var h: StaffHarness

    @Before
    fun setUp() {
        h = StaffHarness()
    }

    @After
    fun tearDown() = h.close()

    private suspend fun allowedSet(): Set<AppPermission> =
        AppPermission.entries.filter { h.auth.isAllowed(it) }.toSet()

    @Test
    fun legacyModeIsUnrestricted() = runBlocking {
        assertEquals(AppPermission.entries.toSet(), allowedSet())
    }

    @Test
    fun ownerHasEveryPermission() = runBlocking {
        h.activateAndSignInOwner()
        assertEquals(AppPermission.entries.toSet(), allowedSet())
        assertEquals(AppPermission.entries.toSet(), h.auth.state.value.permissions)
    }

    @Test
    fun managerHasExactlyTheOperationalTen() = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("مدير", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE)
        h.signIn(StaffHarness.MANAGER_PHONE)
        assertEquals(
            setOf(
                AppPermission.APPLY_DISCOUNT,
                AppPermission.VOID_SALE,
                AppPermission.RECORD_EXPENSE,
                AppPermission.VIEW_REPORTS,
                AppPermission.DAY_CLOSING,
                AppPermission.MANAGE_PRODUCTS,
                AppPermission.MANAGE_STATIONS,
                AppPermission.MANAGE_STATION_PRICING,
                AppPermission.MANAGE_SUPPLIERS,
                AppPermission.SUPPLIER_TRANSACTIONS,
            ),
            allowedSet(),
        )
    }

    @Test
    fun cashierHasNoneOfThePermissions() = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.signIn(StaffHarness.CASHIER_PHONE)
        assertEquals(emptySet<AppPermission>(), allowedSet())
    }

    @Test
    fun staffModeWithoutSessionIsDenied() = runBlocking {
        h.activateAndSignInOwner()
        h.authentication.signOut().value()
        assertEquals(emptySet<AppPermission>(), allowedSet())
    }

    @Test
    fun missingPermissionRowMeansDenied() = runBlocking {
        h.activateAndSignInOwner()
        h.db.openHelper.writableDatabase.execSQL(
            "DELETE FROM role_permissions WHERE roleId = 1 AND permissionId = 'BACKUP_EXPORT'",
        )
        assertFalse(h.auth.isAllowed(AppPermission.BACKUP_EXPORT))
        assertTrue(h.auth.isAllowed(AppPermission.BACKUP_IMPORT))
    }

    @Test
    fun editedMatrixTakesEffectAtCheckTime() = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.signIn(StaffHarness.CASHIER_PHONE)
        assertFalse(h.auth.isAllowed(AppPermission.RECORD_EXPENSE))
        h.db.openHelper.writableDatabase.execSQL(
            "UPDATE role_permissions SET isGranted = 1 " +
                "WHERE roleId = 3 AND permissionId = 'RECORD_EXPENSE'",
        )
        assertTrue(h.auth.isAllowed(AppPermission.RECORD_EXPENSE))
    }

    @Test
    fun deactivatedStaffIsDeniedEvenWithStaleState() = runBlocking {
        h.activateAndSignInOwner()
        val cashierId = h.createStaff(
            "كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE,
        )
        // Grant the cashier a permission, sign in, then deactivate behind the
        // provider's back: the database re-read must still deny.
        h.db.openHelper.writableDatabase.execSQL(
            "UPDATE role_permissions SET isGranted = 1 " +
                "WHERE roleId = 3 AND permissionId = 'RECORD_EXPENSE'",
        )
        h.signIn(StaffHarness.CASHIER_PHONE)
        assertTrue(h.auth.isAllowed(AppPermission.RECORD_EXPENSE))
        val cashier = h.staff.get(cashierId)!!
        h.db.staffDao().update(cashier.copy(isActive = false))
        assertFalse(h.auth.isAllowed(AppPermission.RECORD_EXPENSE))
    }
}
