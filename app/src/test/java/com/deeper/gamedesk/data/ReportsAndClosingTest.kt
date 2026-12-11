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
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.DailyClosingRepository
import com.deeper.gamedesk.data.repo.ExpenseDraft
import com.deeper.gamedesk.data.repo.ExpenseRepository
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PaymentRepository
import com.deeper.gamedesk.data.repo.PeriodReport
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Reports and daily closing on real Room. The fake clock starts at 08:00 UTC, so a test day never crosses midnight. */
@RunWith(RobolectricTestRunner::class)
class ReportsAndClosingTest {

    private val minute = 60_000L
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

    @Before
    fun setUp() {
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

    private suspend fun reportOf(date: LocalDate): PeriodReport =
        reports.report(BusinessDay.startOf(date, zone), BusinessDay.endExclusiveOf(date, zone)).value()

    /**
     * One busy day: a 60 min session with 2 drinks (10.00 each) and a 5.00 discount (total 45.00),
     * paid 30.00 cash (15.00 debt); a stand-alone sale of 25.00 paid in a wallet; a 10.00 expense;
     * and a second session still running. Returns the id of the first session.
     */
    private suspend fun busyDay(): Long {
        val s1 = stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()
        val s2 = stations.add(StationDraft(2, "PS5-2", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()
        val pepsi = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 20, 0, true)).value()
        val chips = products.add(ProductDraft("شيبسي", "سناكس", 2_500L, null, 20, 0, true)).value()

        val session = sessions.start(s1, "أحمد").value()
        sales.addToSession(session, pepsi, 2).value()
        time.advanceMinutes(60)
        sessions.finish(session, Money(500)).value()
        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()

        sales.sell(
            listOf(SaleLine(chips, 1)),
            null,
            payment = SalePaymentInput(Money(2_500), PaymentMethod.WALLET, null, "sale-pay-1"),
        ).value()
        expenses.add(ExpenseDraft(ExpenseCategory.ELECTRICITY, 1_000L, null)).value()
        sessions.start(s2, null).value() // still running at the end of the day
        return session
    }

    @Test
    fun dailyReportHasEveryFigureOnce() = runBlocking {
        busyDay()
        val r = reportOf(today)
        assertEquals(1, r.sessionsCount) // the running session is not counted yet
        assertEquals(1, r.openSessions)
        assertEquals(60 * minute, r.activeMillis)
        assertEquals(3_000L, r.playRevenue.minor)
        assertEquals(2_000L, r.sessionItemsRevenue.minor)
        assertEquals(500L, r.sessionDiscounts.minor)
        assertEquals(2_500L, r.salesGross.minor)
        assertEquals(7_000L, r.totalSales.minor) // 45.00 + 25.00
        assertEquals(5_500L, r.collected.minor)
        assertEquals(3_000L, r.collectedCash.minor)
        assertEquals(2_500L, r.collectedByMethod[PaymentMethod.WALLET]!!.minor)
        assertEquals(1_500L, r.outstanding.minor)
        assertEquals(1_000L, r.expenses.minor)
        assertEquals(2_000L, r.expectedCash.minor) // 30.00 cash - 10.00 expenses
    }

    @Test
    fun tipsAreRevenueButNotBillPayment() = runBlocking {
        val sessionId = busyDay() // 45.00 bill, 30.00 paid, 15.00 still owed
        // The customer pays the 15.00 debt with 20.00 and leaves the 5.00 as a tip.
        payments.paySession(sessionId, Money(2_000), PaymentMethod.CASH, null, "pay-2", tip = true).value()
        val r = reportOf(today)
        assertEquals(500L, r.tips.minor)
        assertEquals(7_000L, r.totalSales.minor) // tips are not sales
        assertEquals(7_500L, r.totalRevenue.minor) // sales + tips
        assertEquals(0L, r.outstanding.minor) // bill fully paid; the tip never paid the bill
        assertEquals(7_500L, r.collected.minor) // all physical money, tip included
    }

    @Test
    fun returnedChangeStaysOutOfCollectedAndDebt() = runBlocking {
        val sessionId = busyDay() // 45.00 bill, 30.00 paid, 15.00 still owed
        // The customer settles the 15.00 debt with 20.00 and takes the 5.00 change back.
        payments.paySession(sessionId, Money(2_000), PaymentMethod.CASH, null, "pay-3").value()
        val r = reportOf(today)
        assertEquals(0L, r.outstanding.minor) // never negative
        assertEquals(7_000L, r.collected.minor) // only the kept 15.00 counts, not the handed 20.00
        assertEquals(0L, r.tips.minor)
        assertEquals(7_000L, r.totalRevenue.minor) // same as totalSales when there are no tips
    }

    @Test
    fun collectingADebtLaterBelongsToTheDayOfPaymentNotTheDayOfSale() = runBlocking {
        val session = busyDay()
        val saleDay = today
        time.advanceMinutes(25 * 60) // the next day
        payments.paySession(session, Money(1_500), PaymentMethod.CASH, null, "pay-2").value()

        val before = reportOf(saleDay)
        assertEquals(7_000L, before.totalSales.minor) // unchanged
        assertEquals(5_500L, before.collected.minor) // the late payment is not added to that day
        assertEquals(0L, before.outstanding.minor) // but the debt of that day is now settled

        val after = reportOf(saleDay.plusDays(1))
        assertEquals(1_500L, after.collected.minor)
        assertEquals(0L, after.totalSales.minor)
    }

    @Test
    fun debtsStationPerformanceAndTopProductsComeFromTheSameData() = runBlocking {
        val session = busyDay()
        val debts = reports.debts().value()
        assertEquals(1, debts.size)
        assertEquals("SESSION", debts.single().kind)
        assertEquals(session, debts.single().id)
        assertEquals(1_500L, debts.single().totalMinor - debts.single().paidMinor)

        val perStation = reports.stationPerformance(0L, Long.MAX_VALUE).value()
        assertEquals(1, perStation.size)
        assertEquals(4_500L, perStation.single().revenueMinor)

        val top = reports.topProducts(0L, Long.MAX_VALUE).value()
        assertEquals(listOf("بيبسي", "شيبسي"), top.map { it.name })
        assertEquals(2, top.first().quantity)
    }

    @Test
    fun observeChangesEmitsImmediatelyAndWhenAPaymentIsRecorded() = runBlocking {
        val sessionId = busyDay() // 45.00 bill, 30.00 paid, 15.00 still owed
        val emissions = mutableListOf<Unit>()
        val job = launch { reports.observeChanges().collect { emissions.add(it) } }
        try {
            // The initial emission, so the observer is registered before the write.
            withTimeout(5_000) { while (emissions.isEmpty()) delay(50) }
            payments.paySession(sessionId, Money(1_500), PaymentMethod.CASH, null, "pay-obs").value()
            withTimeout(5_000) { while (emissions.size < 2) delay(50) }
            assertEquals(2, emissions.size)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun closingRecordsExpectedActualAndDifference() = runBlocking {
        busyDay()
        time.advanceMinutes(24 * 60) // the day is over; only then can it be closed
        val closedDay = today.minusDays(1)
        val closing = closings.close(closedDay, zone, Money(1_900), "عجز بسيط").value()
        assertEquals(2_000L, closing.expectedCashMinor)
        assertEquals(1_900L, closing.actualCashMinor)
        assertEquals(-100L, closing.differenceMinor)
        assertEquals(7_000L, closing.totalSalesMinor)
        assertEquals(1_500L, closing.outstandingMinor)
        assertEquals(closedDay.toString(), closings.forDate(closedDay)!!.businessDate)
        assertTrue(AuditAction.DAY_CLOSED in db.auditDao().all().map { it.action })
    }

    @Test
    fun aDayCanOnlyBeClosedOnceAndItsClosingNeverChanges() = runBlocking {
        busyDay()
        time.advanceMinutes(24 * 60) // the day is over; only then can it be closed
        val closedDay = today.minusDays(1)
        closings.close(closedDay, zone, Money(2_000), null).value()
        assertEquals(FailReason.ALREADY_CLOSED, closings.close(closedDay, zone, Money(9_999), "تعديل").failure())
        assertEquals(2_000L, closings.forDate(closedDay)!!.actualCashMinor) // untouched
    }

    @Test
    fun aFutureDayOrANegativeCountCannotBeClosed() = runBlocking {
        busyDay()
        assertEquals(FailReason.INVALID_INPUT, closings.close(today.plusDays(1), zone, Money.ZERO, null).failure())
        assertEquals(FailReason.INVALID_INPUT, closings.close(today, zone, Money(-1), null).failure())
    }

    @Test
    fun anEmptyDayCanBeClosedWithZeroes() = runBlocking {
        time.advanceMinutes(24 * 60) // the day is over; only then can it be closed
        val closedDay = today.minusDays(1)
        val closing = closings.close(closedDay, zone, Money.ZERO, null).value()
        assertEquals(0L, closing.expectedCashMinor)
        assertEquals(0L, closing.differenceMinor)
        assertEquals(0, closing.sessionsCount)
    }
}
