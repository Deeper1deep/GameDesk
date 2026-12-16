package com.deeper.gamedesk.data.auth

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.backup.BackupRepository
import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.DailyClosingRepository
import com.deeper.gamedesk.data.repo.ExpenseDraft
import com.deeper.gamedesk.data.repo.ExpenseRepository
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.ProductRepository
import com.deeper.gamedesk.data.repo.ReportRepository
import com.deeper.gamedesk.data.repo.SaleLine
import com.deeper.gamedesk.data.repo.SalesRepository
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.StaffDraft
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.failureReason
import com.deeper.gamedesk.testutil.value
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Repository-boundary enforcement with real calls: a cashier is refused every
 * protected operation with no state change, a manager runs operations but not
 * backup/staff, the owner can do everything, legacy mode is unchanged, and a
 * cashier still runs sessions and sales with no discount.
 */
@RunWith(RobolectricTestRunner::class)
class ProtectedOperationTest {

    private lateinit var h: StaffHarness
    private lateinit var stations: StationRepository
    private lateinit var sessions: SessionRepository
    private lateinit var sales: SalesRepository
    private lateinit var expenses: ExpenseRepository
    private lateinit var products: ProductRepository
    private lateinit var reports: ReportRepository
    private lateinit var closings: DailyClosingRepository
    private lateinit var backup: BackupRepository

    @Before
    fun setUp() {
        h = StaffHarness()
        stations = StationRepository(h.db, h.time, h.audit, null, h.auth)
        sessions = SessionRepository(h.db, h.time, h.audit, h.auth)
        sales = SalesRepository(h.db, h.time, h.audit, h.auth)
        expenses = ExpenseRepository(h.db, h.time, h.audit, h.auth)
        products = ProductRepository(h.db, h.audit, h.auth)
        reports = ReportRepository(h.db, h.auth)
        closings = DailyClosingRepository(h.db, h.time, h.audit, reports, h.auth)
        backup = BackupRepository(h.db, h.time, h.audit, h.auth)
    }

    @After
    fun tearDown() = h.close()

    private suspend fun seedStationAndProduct(): Pair<Long, Long> {
        val stationId = stations.add(
            StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE),
        ).value()
        val productId = products.add(
            ProductDraft("بيبسي", "مشروبات", 1_000, null, 10, 0, true),
        ).value()
        return stationId to productId
    }

    @Test
    fun cashierIsRefusedEveryProtectedOperation(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val (stationId, productId) = seedStationAndProduct()
        val saleId = sales.sell(listOf(SaleLine(productId, 1)), null).value().saleId
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.signIn(StaffHarness.CASHIER_PHONE)

        val sessionId = sessions.start(stationId, null).value()
        h.time.advanceMinutes(60)
        // Discount on finish: refused, session still open.
        assertEquals(
            FailReason.UNAUTHORIZED,
            sessions.finish(sessionId, Money(500)).failureReason(),
        )
        // Discount on a sale: refused.
        assertEquals(
            FailReason.UNAUTHORIZED,
            sales.sell(listOf(SaleLine(productId, 1)), null, Money(500)).failureReason(),
        )
        // Void: refused, sale untouched.
        assertEquals(FailReason.UNAUTHORIZED, sales.voidSale(saleId).failureReason())
        // Expense: refused.
        assertEquals(
            FailReason.UNAUTHORIZED,
            expenses.add(ExpenseDraft(ExpenseCategory.RENT, 5_000, null)).failureReason(),
        )
        // Reports: refused.
        assertEquals(FailReason.UNAUTHORIZED, reports.report(0, Long.MAX_VALUE).failureReason())
        assertEquals(FailReason.UNAUTHORIZED, reports.debts().failureReason())
        // Closing: refused.
        assertEquals(
            FailReason.UNAUTHORIZED,
            closings.close(LocalDate.of(2026, 12, 10), ZoneOffset.UTC, Money.ZERO, null)
                .failureReason(),
        )
        // Backup export/import: refused before touching anything.
        assertEquals(
            FailReason.UNAUTHORIZED,
            backup.exportTo(ByteArrayOutputStream()).failureReason(),
        )
        assertEquals(FailReason.UNAUTHORIZED, backup.importJson("{}").failureReason())
        // Staff management: refused.
        assertEquals(
            FailReason.UNAUTHORIZED,
            h.staff.create(
                StaffDraft("جديد", "01555555555", StaffHarness.CASHIER_ROLE), "123456",
            ).failureReason(),
        )
        // Product management: refused.
        assertEquals(
            FailReason.UNAUTHORIZED,
            products.add(ProductDraft("شيبس", "", 500, null, 5, 0, true)).failureReason(),
        )
        assertEquals(
            FailReason.UNAUTHORIZED,
            products.adjustStock(productId, 5).failureReason(),
        )

        // No state changed: one sale, no expenses, session still finishable.
        assertEquals(1, h.db.backupDao().allSales().size)
        assertTrue(h.db.backupDao().allExpenses().isEmpty())
        sessions.finish(sessionId).value()
    }

    @Test
    fun cashierRunsSessionsAndSalesWithoutDiscount(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val (stationId, productId) = seedStationAndProduct()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.signIn(StaffHarness.CASHIER_PHONE)
        val sessionId = sessions.start(stationId, null).value()
        h.time.advanceMinutes(60)
        val finished = sessions.finish(sessionId).value()
        assertTrue(finished.total.isPositive)
        sales.sell(listOf(SaleLine(productId, 2)), null).value()
    }

    @Test
    fun managerRunsOperationsButNotBackupOrStaff() = runBlocking {
        h.activateAndSignInOwner()
        val (stationId, productId) = seedStationAndProduct()
        h.createStaff("مدير", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE)
        h.signIn(StaffHarness.MANAGER_PHONE)

        val sessionId = sessions.start(stationId, null).value()
        h.time.advanceMinutes(60)
        sessions.finish(sessionId, Money(500)).value() // discount allowed
        val saleId = sales.sell(listOf(SaleLine(productId, 1)), null, Money(100)).value().saleId
        sales.voidSale(saleId).value()
        expenses.add(ExpenseDraft(ExpenseCategory.RENT, 5_000, null)).value()
        reports.report(0, Long.MAX_VALUE).value()
        products.add(ProductDraft("شيبس", "", 500, null, 5, 0, true)).value()
        closings.preview(LocalDate.of(2026, 12, 10), ZoneOffset.UTC).value()

        assertEquals(
            FailReason.UNAUTHORIZED,
            backup.exportTo(ByteArrayOutputStream()).failureReason(),
        )
        assertEquals(FailReason.UNAUTHORIZED, backup.importJson("{}").failureReason())
        assertEquals(
            FailReason.UNAUTHORIZED,
            h.staff.create(
                StaffDraft("جديد", "01555555555", StaffHarness.CASHIER_ROLE), "123456",
            ).failureReason(),
        )
        // The shared PIN is owner territory too.
        assertEquals(
            FailReason.UNAUTHORIZED,
            h.settings.setPin(StaffHarness.OWNER_PIN, "9999").failureReason(),
        )
    }

    @Test
    fun ownerCanDoEverything(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val (_, productId) = seedStationAndProduct()
        expenses.add(ExpenseDraft(ExpenseCategory.RENT, 5_000, null)).value()
        reports.report(0, Long.MAX_VALUE).value()
        backup.exportTo(ByteArrayOutputStream()).value()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        products.adjustStock(productId, 5).value()
    }

    @Test
    fun legacyModeAllowsEverythingAsBefore(): Unit = runBlocking {
        val (_, productId) = seedStationAndProduct()
        expenses.add(ExpenseDraft(ExpenseCategory.RENT, 5_000, null)).value()
        reports.report(0, Long.MAX_VALUE).value()
        backup.exportTo(ByteArrayOutputStream()).value()
        sales.sell(listOf(SaleLine(productId, 1)), null, Money(100)).value()
    }

    @Test
    fun staffModeSignedOutIsDeniedNotLegacy() = runBlocking {
        h.activateAndSignInOwner()
        h.authentication.signOut().value()
        assertEquals(
            FailReason.UNAUTHORIZED,
            expenses.add(ExpenseDraft(ExpenseCategory.RENT, 5_000, null)).failureReason(),
        )
        assertEquals(FailReason.UNAUTHORIZED, reports.report(0, Long.MAX_VALUE).failureReason())
    }
}
