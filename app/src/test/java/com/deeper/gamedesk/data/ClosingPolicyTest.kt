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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the daily-closing policy (A5): only a day that is over can be closed,
 * a closing can be reopened and closed again, and nothing may be posted into a closed day.
 * The closed-day guards date postings in the device zone, so the tests pin it to UTC.
 */
@RunWith(RobolectricTestRunner::class)
class ClosingPolicyTest {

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

    /** Day-one activity: a finished 60-minute session (3,000) paid 3,000 cash. */
    private suspend fun dayOneActivity(): Long {
        val station = stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()
        val session = sessions.start(station, "أحمد").value()
        time.advanceMinutes(60)
        sessions.finish(session).value()
        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()
        return session
    }

    private suspend fun actions(): List<String> = db.auditDao().all().map { it.action }

    /** Moves the fake clock back to the closed day, as a device clock set backwards would. */
    private fun moveClockBackTo(day: LocalDate, hour: Int) {
        time.wall = BusinessDay.startOf(day, zone) + hour * 3_600_000L
        time.elapsed += 60_000L // monotonic time never goes backwards
    }

    @Test
    fun todayCannotBeClosedWhileItIsInProgress() = runBlocking {
        dayOneActivity()
        assertEquals(FailReason.INVALID_INPUT, closings.close(today, zone, Money(3_000), null).failure())
        assertEquals(FailReason.INVALID_INPUT, closings.close(today.plusDays(1), zone, Money.ZERO, null).failure())
        assertNull(closings.forDate(today))
    }

    @Test
    fun aMidDayPreviewIsNotAClosing() = runBlocking {
        dayOneActivity()
        val preview = closings.preview(today, zone).value()
        assertEquals(3_000L, preview.collected.minor)
        assertNull(closings.forDate(today)) // a preview is never stored as a closing
    }

    @Test
    fun aPastDayCanBeClosedAndReopenedAndClosedAgain() = runBlocking {
        dayOneActivity()
        time.advanceMinutes(24 * 60)
        val closedDay = today.minusDays(1)

        val first = closings.close(closedDay, zone, Money(3_000), null).value()
        assertEquals(3_000L, first.expectedCashMinor)
        assertEquals(0L, first.differenceMinor)

        closings.reopen(closedDay, "تصحيح").value()
        assertNull(closings.forDate(closedDay))
        assertTrue(AuditAction.DAY_REOPENED in actions())

        val second = closings.close(closedDay, zone, Money(2_900), "بعد التصحيح").value()
        assertEquals(2_900L, second.actualCashMinor)
        assertEquals(-100L, second.differenceMinor)
        assertEquals(2, actions().count { it == AuditAction.DAY_CLOSED })
    }

    @Test
    fun reopeningADayThatWasNeverClosedIsNotFound() = runBlocking {
        assertEquals(FailReason.NOT_FOUND, closings.reopen(today.minusDays(1)).failure())
    }

    @Test
    fun aBackdatedExpenseIntoAClosedDayIsRefused() = runBlocking {
        dayOneActivity()
        val closedDay = today
        time.advanceMinutes(24 * 60)
        closings.close(closedDay, zone, Money(3_000), null).value()

        val spentAt = BusinessDay.startOf(closedDay, zone) + 12 * 3_600_000L
        val outcome = expenses.add(ExpenseDraft(ExpenseCategory.ELECTRICITY, 1_000L, null), spentAt)
        assertEquals(FailReason.ALREADY_CLOSED, outcome.failure())
        val report = reports.report(BusinessDay.startOf(closedDay, zone), BusinessDay.endExclusiveOf(closedDay, zone)).value()
        assertEquals(0L, report.expenses.minor) // the closed day's figures are untouched
    }

    @Test
    fun editingOrVoidingAnExpenseOfAClosedDayIsRefused() = runBlocking {
        val expenseId = expenses.add(ExpenseDraft(ExpenseCategory.ELECTRICITY, 1_000L, null)).value()
        val closedDay = today
        time.advanceMinutes(24 * 60)
        closings.close(closedDay, zone, Money.ZERO, null).value()

        assertEquals(
            FailReason.ALREADY_CLOSED,
            expenses.update(expenseId, ExpenseDraft(ExpenseCategory.RENT, 2_000L, null)).failure(),
        )
        assertEquals(FailReason.ALREADY_CLOSED, expenses.void(expenseId).failure())
        assertEquals(1_000L, db.expenseDao().get(expenseId)!!.amountMinor) // untouched
    }

    @Test
    fun aPaymentIntoAClosedDayIsRefusedButAReplayIsStillAnswered() = runBlocking {
        val session = dayOneActivity() // paid 3,000 in full on day one
        val closedDay = today
        time.advanceMinutes(24 * 60)
        closings.close(closedDay, zone, Money(3_000), null).value()

        moveClockBackTo(closedDay, 10)
        // A new payment dated on the closed day is refused.
        assertEquals(
            FailReason.ALREADY_CLOSED,
            payments.paySession(session, Money(1_000), PaymentMethod.CASH, null, "pay-2").failure(),
        )
        // Replaying the payment that was already recorded is still answered, not an error.
        val replay = payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()
        assertEquals(3_000L, replay.paid.minor)
        assertEquals(1, db.paymentDao().countForSession(session))
    }

    @Test
    fun aSaleIntoAClosedDayIsRefused() = runBlocking {
        val product = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)).value()
        val closedDay = today
        time.advanceMinutes(24 * 60)
        closings.close(closedDay, zone, Money.ZERO, null).value()

        moveClockBackTo(closedDay, 10)
        assertEquals(
            FailReason.ALREADY_CLOSED,
            sales.sell(listOf(SaleLine(product, 1)), null).failure(),
        )
        assertEquals(10, db.productDao().get(product)!!.stockQty) // no stock taken
    }

    @Test
    fun finishingASessionIntoAClosedDayIsRefused(): Unit = runBlocking {
        val station = stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()
        val session = sessions.start(station, "أحمد").value()
        time.advanceMinutes(60)
        val closedDay = today
        time.advanceMinutes(24 * 60)
        closings.close(closedDay, zone, Money.ZERO, null).value()

        moveClockBackTo(closedDay, 10)
        assertEquals(FailReason.ALREADY_CLOSED, sessions.finish(session).failure())
        assertEquals("RUNNING", db.sessionDao().get(session)!!.status.name) // still open, nothing billed

        time.advanceMinutes(24 * 60) // back to an open day: finishing works
        sessions.finish(session).value()
    }

    @Test
    fun voidingAPaymentOfAClosedDayIsRefused() = runBlocking {
        val session = dayOneActivity()
        val paymentId = db.paymentDao().findByKey("pay-1")!!.id
        val closedDay = today
        time.advanceMinutes(24 * 60)
        closings.close(closedDay, zone, Money(3_000), null).value()

        assertEquals(FailReason.ALREADY_CLOSED, payments.voidSessionPayment(paymentId).failure())
        assertEquals(3_000L, db.paymentDao().paidForSession(session)) // still collected
    }

    @Test
    fun voidingASaleOfAClosedDayIsRefused() = runBlocking {
        val product = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)).value()
        val sale = sales.sell(
            listOf(SaleLine(product, 1)),
            null,
            payment = SalePaymentInput(Money(1_000), PaymentMethod.CASH, null, "sale-key"),
        ).value()
        val closedDay = today
        time.advanceMinutes(24 * 60)
        closings.close(closedDay, zone, Money(1_000), null).value()

        assertEquals(FailReason.ALREADY_CLOSED, sales.voidSale(sale.saleId).failure())
        assertEquals("COMPLETED", db.saleDao().get(sale.saleId)!!.status.name)
    }

    @Test
    fun reopeningUnblocksPostingsIntoTheDay() = runBlocking {
        dayOneActivity()
        val closedDay = today
        time.advanceMinutes(24 * 60)
        closings.close(closedDay, zone, Money(3_000), null).value()

        closings.reopen(closedDay).value()
        val spentAt = BusinessDay.startOf(closedDay, zone) + 12 * 3_600_000L
        expenses.add(ExpenseDraft(ExpenseCategory.ELECTRICITY, 1_000L, null), spentAt).value()

        val reclosed = closings.close(closedDay, zone, Money(2_000), null).value()
        assertEquals(2_000L, reclosed.expectedCashMinor) // 3,000 collected - 1,000 expenses
        assertEquals(1_000L, reclosed.expensesMinor)
    }
}
