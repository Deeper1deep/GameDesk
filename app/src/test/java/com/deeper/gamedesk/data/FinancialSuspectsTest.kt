package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.DailyClosingRepository
import com.deeper.gamedesk.data.repo.ExpenseDraft
import com.deeper.gamedesk.data.repo.ExpenseRepository
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PaymentRepository
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.ProductRepository
import com.deeper.gamedesk.data.repo.ReportRepository
import com.deeper.gamedesk.data.repo.SaleLine
import com.deeper.gamedesk.data.repo.SalePaymentInput
import com.deeper.gamedesk.data.repo.SalesRepository
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.testutil.FakeTimeSource
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.TimeZone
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
 * Suspected defects S1-S6, each investigated with a test. The Phase 1 audit document was not
 * available in the workspace, so these are the six suspicions found by reviewing the financial
 * code paths: each test pins what the code actually does, and the verdict is in its name and
 * comment. Fixed: S4. Reproduced, needs a schema change: S1. Not defects: S2, S3, S5, S6.
 */
@RunWith(RobolectricTestRunner::class)
class FinancialSuspectsTest {

    private val zone = ZoneOffset.UTC
    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var stations: StationRepository
    private lateinit var sessions: SessionRepository
    private lateinit var payments: PaymentRepository
    private lateinit var products: ProductRepository
    private lateinit var sales: SalesRepository
    private lateinit var expenses: ExpenseRepository
    private lateinit var reports: ReportRepository
    private lateinit var closings: DailyClosingRepository
    private lateinit var previousZone: TimeZone

    @Before
    fun setUp() {
        previousZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, GameDeskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        time = FakeTimeSource()
        val audit = AuditLogger(db.auditDao(), time)
        stations = StationRepository(db, time, audit)
        sessions = SessionRepository(db, time, audit)
        payments = PaymentRepository(db, time, audit)
        products = ProductRepository(db, audit)
        sales = SalesRepository(db, time, audit)
        expenses = ExpenseRepository(db, time, audit)
        reports = ReportRepository(db)
        closings = DailyClosingRepository(db, time, audit, reports)
    }

    @After
    fun tearDown() {
        db.close()
        TimeZone.setDefault(previousZone)
    }

    private fun <T> Outcome<T>.value(): T {
        assertTrue("expected Ok but was $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }

    private fun Outcome<*>.failure(): FailReason {
        assertTrue("expected Fail but was $this", this is Outcome.Fail)
        return (this as Outcome.Fail).reason
    }

    private val today: LocalDate get() = BusinessDay.dateOf(time.wall, zone)

    private suspend fun runningSession(): Long {
        val station = stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()
        return sessions.start(station, "أحمد").value()
    }

    // ---- S1: a sale without a payment has no idempotency protection -----------------------
    //
    // REPRODUCED. The sale-creation key lives only inside SalePaymentInput, so a sale made
    // without a payment records no key anywhere: sending the same sale twice creates two
    // sales and takes stock twice. Fixing it needs a schema change (an idempotencyKey column
    // on sales) — documented in the Phase 1 report, not done here.

    @Test
    fun sellingTheSameLinesTwiceWithoutAPaymentCreatesTwoSales() = runBlocking {
        val a = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)).value()
        val lines = listOf(SaleLine(a, 2))
        sales.sell(lines, null).value()
        sales.sell(lines, null).value() // the same sale, sent again: no key was ever recorded

        assertEquals(2, sales.observeSalesBetween(0L, Long.MAX_VALUE).first().size)
        assertEquals(6, db.productDao().get(a)!!.stockQty) // stock taken twice
    }

    // ---- S2: a tip-only payment on a zero bill ---------------------------------------------
    //
    // NOT A DEFECT. A session given away free (100% discount, total 0) still accepts a tip:
    // the money entered the drawer, it counts as tip revenue, and the bill stays settled at
    // zero. With no tip chosen, nothing is recorded at all (A1).

    @Test
    fun aTipOnAZeroBillIsKeptAsTipRevenueAndTheBillStaysZero() = runBlocking {
        val session = runningSession()
        time.advanceMinutes(60)
        val finished = sessions.finish(session, Money(3_000)).value() // 100% discount
        assertEquals(0L, finished.total.minor)

        payments.paySession(session, Money(500), PaymentMethod.CASH, null, "tip-1", tip = true).value()
        val settlement = payments.settlementOfSession(session).value()
        assertEquals(0L, settlement.paid.minor) // the tip never pays the bill
        assertEquals(0L, settlement.remaining.minor)
        val report = reports.report(0L, Long.MAX_VALUE).value()
        assertEquals(500L, report.tips.minor)
        assertEquals(500L, report.collected.minor)
        assertTrue(reports.debts().value().isEmpty())
    }

    // ---- S3: a stand-alone sale overpayment cannot be left as a tip ------------------------
    //
    // NOT A DEFECT (by design). SalePaymentInput has no tip flag, so overpaying a sale is
    // refused instead of keeping the excess. Whether sales should take tips is a product
    // decision for a later phase, not a bug to fix here.

    @Test
    fun aSaleOverpaymentIsRefusedBecauseSalesHaveNoTipPath() = runBlocking {
        val a = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)).value()
        val outcome = sales.sell(
            listOf(SaleLine(a, 1)),
            null,
            payment = SalePaymentInput(Money(1_500), PaymentMethod.CASH, null, "over-key"),
        )
        assertEquals(FailReason.OVERPAYMENT, outcome.failure())
        assertTrue(sales.observeSalesBetween(0L, Long.MAX_VALUE).first().isEmpty()) // no sale created
        assertEquals(10, db.productDao().get(a)!!.stockQty)
    }

    // ---- S4: an expense dated in the future ------------------------------------------------
    //
    // REPRODUCED AND FIXED. A future-dated expense used to be accepted, so money that had not
    // left the drawer yet counted against a future day's closing (and was missing from today's).
    // Future dates are now refused; backdating into an open past day still works.

    @Test
    fun anExpenseDatedInTheFutureIsRefused() = runBlocking {
        val tomorrow = BusinessDay.startOf(today.plusDays(1), zone) + 12 * 3_600_000L
        assertEquals(
            FailReason.INVALID_INPUT,
            expenses.add(ExpenseDraft(ExpenseCategory.ELECTRICITY, 1_000L, null), tomorrow).failure(),
        )
        assertEquals(0L, db.expenseDao().observeTotalBetween(0L, Long.MAX_VALUE).first())
    }

    @Test
    fun anExpenseBackdatedIntoAnOpenPastDayIsStillAccepted() = runBlocking {
        val yesterday = BusinessDay.startOf(today.minusDays(1), zone) + 12 * 3_600_000L
        expenses.add(ExpenseDraft(ExpenseCategory.ELECTRICITY, 1_000L, null), yesterday).value()
        val report = reports.report(BusinessDay.startOf(today.minusDays(1), zone), BusinessDay.endExclusiveOf(today.minusDays(1), zone)).value()
        assertEquals(1_000L, report.expenses.minor)
    }

    // ---- S5: a session crossing midnight splits item counts from revenue -------------------
    //
    // NOT A DEFECT (documented split). Products are counted on the day they were sold
    // (addedAtWall), while a session's revenue belongs to the day it ended. A session that
    // starts at 23:00 and ends at 00:30 shows its drink in day one's top products and its
    // money in day two's report — by design, not double counting.

    @Test
    fun aSessionCrossingMidnightCountsItsItemsOnDayOneAndItsRevenueOnDayTwo() = runBlocking {
        time.wall = BusinessDay.startOf(today, zone) + 23 * 3_600_000L // 23:00 on day one
        val dayOne = today
        val pepsi = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)).value()
        val session = runningSession()
        sales.addToSession(session, pepsi, 1).value()
        time.advanceMinutes(90) // ends 00:30 on day two
        sessions.finish(session).value()

        val dayOneReport = reports.report(BusinessDay.startOf(dayOne, zone), BusinessDay.endExclusiveOf(dayOne, zone)).value()
        assertEquals(0, dayOneReport.sessionsCount)
        assertEquals(0L, dayOneReport.totalSales.minor)
        assertEquals(listOf("بيبسي"), reports.topProducts(BusinessDay.startOf(dayOne, zone), BusinessDay.endExclusiveOf(dayOne, zone)).value().map { it.name })

        val dayTwo = dayOne.plusDays(1)
        val dayTwoReport = reports.report(BusinessDay.startOf(dayTwo, zone), BusinessDay.endExclusiveOf(dayTwo, zone)).value()
        assertEquals(1, dayTwoReport.sessionsCount)
        assertEquals(5_500L, dayTwoReport.totalSales.minor) // 45 play + 10 items
    }

    // ---- S6: closing figures going stale between preview and confirm -----------------------
    //
    // NOT REPRODUCED. close() re-reads the report inside its own transaction, so a posting
    // that lands after the preview is included in the closing that is actually written.

    @Test
    fun aClosingIncludesPostingsMadeAfterItsPreview() = runBlocking {
        val session = runningSession()
        time.advanceMinutes(60)
        sessions.finish(session).value()
        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()
        val closedDay = today
        time.advanceMinutes(24 * 60)

        val preview = closings.preview(closedDay, zone).value()
        assertEquals(Money(3_000), preview.expectedCash)
        // A backdated expense lands after the preview, while the day is still open.
        expenses.add(
            ExpenseDraft(ExpenseCategory.ELECTRICITY, 1_000L, null),
            BusinessDay.startOf(closedDay, zone) + 12 * 3_600_000L,
        ).value()

        val closing = closings.close(closedDay, zone, Money(2_000), null).value()
        assertEquals(2_000L, closing.expectedCashMinor) // 3,000 collected - 1,000 expenses
        assertEquals(1_000L, closing.expensesMinor)
    }
}
