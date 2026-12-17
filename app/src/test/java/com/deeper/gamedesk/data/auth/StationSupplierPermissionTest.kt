package com.deeper.gamedesk.data.auth

import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.ProductRepository
import com.deeper.gamedesk.data.repo.PurchaseDraft
import com.deeper.gamedesk.data.repo.PurchaseLineInput
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.data.repo.SupplierDraft
import com.deeper.gamedesk.data.repo.SupplierPaymentDraft
import com.deeper.gamedesk.data.repo.SupplierRepository
import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.failureReason
import com.deeper.gamedesk.testutil.value
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the station/device and supplier gates. Every call goes straight to the
 * repository, so these fail if a gate lives only in the UI. A refused call must change nothing.
 */
@RunWith(RobolectricTestRunner::class)
class StationSupplierPermissionTest {

    private lateinit var h: StaffHarness
    private lateinit var stations: StationRepository
    private lateinit var suppliers: SupplierRepository
    private lateinit var products: ProductRepository

    @Before
    fun setUp() {
        h = StaffHarness()
        stations = StationRepository(h.db, h.time, h.audit, null, h.auth)
        suppliers = SupplierRepository(h.db, h.time, h.audit, null, h.auth)
        products = ProductRepository(h.db, h.audit, h.auth)
    }

    @After
    fun tearDown() = h.close()

    private fun stationDraft(number: Int = 1, rate: Long = 3_000L) =
        StationDraft(number, "PS5-$number", StationType.PS5, rate, null, null, StationStatus.AVAILABLE)

    private suspend fun signInAs(roleId: Long, phone: String) {
        h.createStaff("موظف", phone, roleId)
        h.signIn(phone)
    }

    @Test
    fun cashierCannotManageStationsOrPricing(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val stationId = stations.add(stationDraft()).value()
        signInAs(StaffHarness.CASHIER_ROLE, StaffHarness.CASHIER_PHONE)

        assertEquals(FailReason.UNAUTHORIZED, stations.add(stationDraft(2)).failureReason())
        assertEquals(FailReason.UNAUTHORIZED, stations.update(stationId, stationDraft(1, 9_000L)).failureReason())
        assertEquals(FailReason.UNAUTHORIZED, stations.archive(stationId).failureReason())

        val unchanged = stations.get(stationId)!!
        assertEquals(3_000L, unchanged.hourlyRateMinor)
        assertEquals(false, unchanged.archived)
    }

    @Test
    fun managerManagesStationsAndPricingByDefault(): Unit = runBlocking {
        h.activateAndSignInOwner()
        signInAs(StaffHarness.MANAGER_ROLE, StaffHarness.MANAGER_PHONE)

        val id = stations.add(stationDraft()).value()
        stations.update(id, stationDraft(1, 4_000L)).value()
        assertEquals(4_000L, stations.get(id)!!.hourlyRateMinor)
        stations.archive(id).value()
    }

    @Test
    fun stationEditWithoutPricingGrantCannotChangeTheRate(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val stationId = stations.add(stationDraft()).value()
        val managerId = h.createStaff("مدير", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE)
        // Owner revokes only the pricing grant from this manager.
        h.staff.setStaffOverride(managerId, AppPermission.MANAGE_STATION_PRICING, false).value()
        h.authentication.signOut().value()
        h.signIn(StaffHarness.MANAGER_PHONE)

        // Renaming (same rate) is allowed; changing the rate is refused and nothing is written.
        stations.update(stationId, stationDraft(1, 3_000L).copy(name = "PS5 VIP")).value()
        assertEquals("PS5 VIP", stations.get(stationId)!!.name)
        assertEquals(
            FailReason.UNAUTHORIZED,
            stations.update(stationId, stationDraft(1, 8_000L)).failureReason(),
        )
        assertEquals(3_000L, stations.get(stationId)!!.hourlyRateMinor)
        // Adding a station sets a rate, so it needs the pricing grant too.
        assertEquals(FailReason.UNAUTHORIZED, stations.add(stationDraft(2)).failureReason())
    }

    @Test
    fun cashierCannotManageSuppliersOrTheirMoney(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val supplierId = suppliers.add(SupplierDraft("مورد", null, null, null)).value()
        val productId = products.add(ProductDraft("بيبسي", "مشروبات", 1_000, null, 10, 0, true)).value()
        signInAs(StaffHarness.CASHIER_ROLE, StaffHarness.CASHIER_PHONE)

        assertEquals(
            FailReason.UNAUTHORIZED,
            suppliers.add(SupplierDraft("مورد 2", null, null, null)).failureReason(),
        )
        assertEquals(
            FailReason.UNAUTHORIZED,
            suppliers.update(supplierId, SupplierDraft("اسم جديد", null, null, null)).failureReason(),
        )
        assertEquals(FailReason.UNAUTHORIZED, suppliers.archive(supplierId).failureReason())
        assertEquals(FailReason.UNAUTHORIZED, suppliers.delete(supplierId).failureReason())
        assertEquals(
            FailReason.UNAUTHORIZED,
            suppliers.createPurchase(
                PurchaseDraft(supplierId, listOf(PurchaseLineInput(productId, 5, 500)), 0, null, null),
            ).failureReason(),
        )
        assertEquals(
            FailReason.UNAUTHORIZED,
            suppliers.recordPayment(
                SupplierPaymentDraft(supplierId, null, 100, PaymentMethod.CASH, null),
            ).failureReason(),
        )

        // Nothing changed: same name, not archived, stock untouched, no purchase recorded.
        val supplier = suppliers.get(supplierId)!!
        assertEquals("مورد", supplier.name)
        assertEquals(false, supplier.isArchived)
        assertEquals(0L, suppliers.balance(supplierId))
        assertEquals(10, h.db.productDao().get(productId)!!.stockQty)
    }

    @Test
    fun managerRunsSupplierWorkflow(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val productId = products.add(ProductDraft("بيبسي", "مشروبات", 1_000, null, 10, 0, true)).value()
        signInAs(StaffHarness.MANAGER_ROLE, StaffHarness.MANAGER_PHONE)

        val supplierId = suppliers.add(SupplierDraft("مورد", null, null, null)).value()
        suppliers.createPurchase(
            PurchaseDraft(supplierId, listOf(PurchaseLineInput(productId, 5, 500)), 0, null, null),
        ).value()
        suppliers.recordPayment(
            SupplierPaymentDraft(supplierId, null, 1_000, PaymentMethod.CASH, null),
        ).value()
        assertEquals(1_500L, suppliers.balance(supplierId))
        assertEquals(15, h.db.productDao().get(productId)!!.stockQty)
    }

    @Test
    fun ownerHasFullAccess(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val stationId = stations.add(stationDraft()).value()
        stations.update(stationId, stationDraft(1, 5_000L)).value()
        val supplierId = suppliers.add(SupplierDraft("مورد", null, null, null)).value()
        suppliers.update(supplierId, SupplierDraft("مورد معدل", null, null, null)).value()
        suppliers.delete(supplierId).value()
        stations.archive(stationId).value()
        assertNull(suppliers.get(supplierId))
    }

    @Test
    fun signedOutStaffModeIsDeniedEverywhere(): Unit = runBlocking {
        h.activateAndSignInOwner()
        h.authentication.signOut().value()
        assertEquals(FailReason.UNAUTHORIZED, stations.add(stationDraft()).failureReason())
        assertEquals(
            FailReason.UNAUTHORIZED,
            suppliers.add(SupplierDraft("مورد", null, null, null)).failureReason(),
        )
    }

    @Test
    fun coldStartGivesExistingManagerTheNewPermissionRows(): Unit = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("مدير", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE)
        h.authentication.signOut().value()
        // Simulate a database created before the new permissions existed.
        h.db.openHelper.writableDatabase.execSQL(
            "DELETE FROM role_permissions WHERE permissionId IN " +
                "('MANAGE_STATIONS','MANAGE_STATION_PRICING','MANAGE_SUPPLIERS','SUPPLIER_TRANSACTIONS')",
        )
        h.authentication.onColdStart()
        assertEquals(3 * AppPermission.entries.size, h.db.rolePermissionDao().all().size)
        h.signIn(StaffHarness.MANAGER_PHONE)
        stations.add(stationDraft()).value()
    }
}
