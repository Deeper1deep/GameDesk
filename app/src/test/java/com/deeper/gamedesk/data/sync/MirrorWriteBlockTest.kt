package com.deeper.gamedesk.data.sync

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.auth.CredentialService
import com.deeper.gamedesk.data.backup.BackupRepository
import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.db.SyncState
import com.deeper.gamedesk.data.repo.CustomerDraft
import com.deeper.gamedesk.data.repo.CustomerRepository
import com.deeper.gamedesk.data.repo.DailyClosingRepository
import com.deeper.gamedesk.data.repo.ExpenseDraft
import com.deeper.gamedesk.data.repo.ExpenseRepository
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PaymentRepository
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.ProductRepository
import com.deeper.gamedesk.data.repo.PurchaseDraft
import com.deeper.gamedesk.data.repo.PurchaseLineInput
import com.deeper.gamedesk.data.repo.ReportRepository
import com.deeper.gamedesk.data.repo.SaleLine
import com.deeper.gamedesk.data.repo.SalesRepository
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.SettingsRepository
import com.deeper.gamedesk.data.repo.StaffDraft
import com.deeper.gamedesk.data.repo.StaffRepository
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.data.repo.SupplierDraft
import com.deeper.gamedesk.data.repo.SupplierPaymentDraft
import com.deeper.gamedesk.data.repo.SupplierRepository
import com.deeper.gamedesk.testutil.failureReason
import com.deeper.gamedesk.testutil.value
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The mirror write block is enforced at the repository boundary: every
 * mutating operation rejects with MIRROR_READ_ONLY before any database
 * change, while reads, reports and backup export keep working. Primary and
 * unconfigured devices write exactly as before.
 */
@RunWith(RobolectricTestRunner::class)
class MirrorWriteBlockTest {

    private lateinit var device: SyncDevice

    @Before
    fun setUp() {
        device = SyncDevice()
    }

    @After
    fun tearDown() = device.close()

    private suspend fun makeMirror() {
        device.db.syncStateDao().insert(
            SyncState(
                deviceId = "mirror-1", deviceLabel = "mirror",
                authorityRole = "MIRROR", syncEnabled = true,
                createdAt = device.time.wallMillis(),
            ),
        )
        device.roleProvider.refresh()
    }

    private fun assertMirrorBlocked(outcome: Outcome<*>) {
        assertEquals(FailReason.MIRROR_READ_ONLY, outcome.failureReason())
    }

    @Test
    fun mirrorRejectsEveryBusinessWriteAndDbUnchanged(): Unit = runBlocking {
        makeMirror()
        val db = device.db
        val policy = device.roleProvider
        val products = ProductRepository(db, device.audit, null, policy)
        val sales = SalesRepository(db, device.time, device.audit, null, policy)
        val sessions = SessionRepository(db, device.time, device.audit, null, policy)
        val payments = PaymentRepository(db, device.time, device.audit, policy)
        val expenses = ExpenseRepository(db, device.time, device.audit, null, policy)
        val customers = CustomerRepository(db, device.time, device.audit, policy)
        val suppliers = SupplierRepository(db, device.time, device.audit, policy)
        val stations = StationRepository(db, device.time, device.audit, policy)
        val staff = StaffRepository(
            db, device.time, device.audit, CredentialService(1_000), null, policy,
        )
        val settings = SettingsRepository(db, device.audit, null, policy)
        val reports = ReportRepository(db, null)
        val closings = DailyClosingRepository(
            db, device.time, device.audit, reports, null, policy,
        )
        val backup = BackupRepository(db, device.time, device.audit, null, policy)

        assertMirrorBlocked(
            products.add(ProductDraft("pepsi", "drinks", 1000, 600, 5, 1, true)),
        )
        assertMirrorBlocked(products.adjustStock(1, 3))
        assertMirrorBlocked(products.setActive(1, false))
        assertMirrorBlocked(sales.sell(listOf(SaleLine(1, 1)), null))
        assertMirrorBlocked(sales.addToSession(1, 1, 1))
        assertMirrorBlocked(sales.voidSale(1))
        assertMirrorBlocked(sales.voidSessionItem(1))
        assertMirrorBlocked(sales.paySale(1, Money(1000), PaymentMethod.CASH, null, "k"))
        assertMirrorBlocked(sessions.start(1, null, null, null))
        assertMirrorBlocked(sessions.pause(1))
        assertMirrorBlocked(sessions.resume(1))
        assertMirrorBlocked(sessions.extend(1, 60_000))
        assertMirrorBlocked(sessions.finish(1))
        assertMirrorBlocked(sessions.autoStopIfDue(1))
        assertMirrorBlocked(
            payments.paySession(1, Money(1000), PaymentMethod.CASH, null, "k"),
        )
        assertMirrorBlocked(payments.voidSessionPayment(1))
        assertMirrorBlocked(
            expenses.add(ExpenseDraft(ExpenseCategory.RENT, 1000, null)),
        )
        assertMirrorBlocked(customers.add(CustomerDraft("أحمد", null, null)))
        assertMirrorBlocked(customers.addPoints(1, 10))
        assertMirrorBlocked(suppliers.add(SupplierDraft("مورد", null, null, null)))
        assertMirrorBlocked(
            suppliers.createPurchase(
                PurchaseDraft(1, listOf(PurchaseLineInput(1, 1, 1000)), 0, null, null),
            ),
        )
        assertMirrorBlocked(
            suppliers.recordPayment(
                SupplierPaymentDraft(1, null, 1000, PaymentMethod.CASH, null),
            ),
        )
        assertMirrorBlocked(
            stations.add(
                StationDraft(1, "PS5", StationType.PS5, 5000, null, null, StationStatus.AVAILABLE),
            ),
        )
        assertMirrorBlocked(staff.create(StaffDraft("موظف", "01001234567", 3), "123456"))
        assertMirrorBlocked(staff.setRolePermission(3, com.deeper.gamedesk.data.auth.AppPermission.VIEW_REPORTS, true))
        assertMirrorBlocked(settings.save(ShopSettings(shopName = "shop")))
        assertMirrorBlocked(settings.saveEnabledMethods(listOf(PaymentMethod.CASH)))
        assertMirrorBlocked(
            closings.close(LocalDate.now(), ZoneId.systemDefault(), Money.ZERO, null),
        )
        assertMirrorBlocked(closings.reopen(LocalDate.now()))
        assertMirrorBlocked(backup.importJson("{}"))
        assertMirrorBlocked(backup.importStream(ByteArrayInputStream("{}".toByteArray())))

        // Nothing was written.
        val dao = db.backupDao()
        assertTrue(dao.allProducts().isEmpty())
        assertTrue(dao.allSales().isEmpty())
        assertTrue(dao.allSessions().isEmpty())
        assertTrue(dao.allExpenses().isEmpty())
        assertTrue(dao.allCustomers().isEmpty())
        assertTrue(dao.allSuppliers().isEmpty())
        assertTrue(dao.allStations().isEmpty())
        assertTrue(dao.allStaff().isEmpty())
        assertTrue(dao.allDailyClosings().isEmpty())
    }

    @Test
    fun mirrorReadsReportsAndBackupExportStillWork(): Unit = runBlocking {
        makeMirror()
        val backup = BackupRepository(device.db, device.time, device.audit, null, device.roleProvider)
        val out = ByteArrayOutputStream()
        backup.exportTo(out).value()
        assertTrue(out.size() > 0)
        val products = ProductRepository(device.db, device.audit, null, device.roleProvider)
        assertTrue(products.observeAll().first().isEmpty())
    }

    @Test
    fun unconfiguredAndPrimaryDevicesWriteAsBefore(): Unit = runBlocking {
        val products = ProductRepository(device.db, device.audit, null, device.roleProvider)
        // Unconfigured: no sync_state row at all.
        products.add(ProductDraft("pepsi", "drinks", 1000, 600, 5, 1, true)).value()
        // Primary: unrestricted.
        device.db.syncStateDao().insert(
            SyncState(
                deviceId = "primary-1", deviceLabel = "primary",
                authorityRole = "PRIMARY", syncEnabled = true,
                createdAt = device.time.wallMillis(),
            ),
        )
        device.roleProvider.refresh()
        products.adjustStock(1, 3).value()
        assertEquals(8, device.db.backupDao().allProducts().single().stockQty)
    }

    @Test
    fun mirrorBlockAppliesEvenWhenSyncDisabled(): Unit = runBlocking {
        device.db.syncStateDao().insert(
            SyncState(
                deviceId = "mirror-1", deviceLabel = "mirror",
                authorityRole = "MIRROR", syncEnabled = false,
                createdAt = device.time.wallMillis(),
            ),
        )
        device.roleProvider.refresh()
        val products = ProductRepository(device.db, device.audit, null, device.roleProvider)
        assertMirrorBlocked(
            products.add(ProductDraft("pepsi", "drinks", 1000, 600, 5, 1, true)),
        )
    }
}
