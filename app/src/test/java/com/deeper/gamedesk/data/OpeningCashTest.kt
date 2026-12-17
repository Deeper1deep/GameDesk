package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.DailyClosingRepository
import com.deeper.gamedesk.data.repo.DayOpeningRepository
import com.deeper.gamedesk.data.repo.ExpenseDraft
import com.deeper.gamedesk.data.repo.ExpenseRepository
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.ReportRepository
import com.deeper.gamedesk.testutil.FakeTimeSource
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
 * The cash the drawer starts the day with. Expected cash is opening + cash received - cash
 * expenses, a day with no recorded float behaves exactly as it did before floats existed, and
 * one day's float never counts for another day.
 */
@RunWith(RobolectricTestRunner::class)
class OpeningCashTest {

    private val zone = ZoneOffset.UTC
    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var expenses: ExpenseRepository
    private lateinit var closings: DailyClosingRepository
    private lateinit var openings: DayOpeningRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, GameDeskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        time = FakeTimeSource()
        val audit = AuditLogger(db.auditDao(), time)
        expenses = ExpenseRepository(db, time, audit)
        closings = DailyClosingRepository(db, time, audit, ReportRepository(db))
        openings = DayOpeningRepository(db, time, audit)
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** The day the fake clock starts on. Captured before a test moves the clock. */
    private fun dayNow(): LocalDate = BusinessDay.dateOf(time.wallMillis(), zone)

    private fun noonOf(date: LocalDate): Long = BusinessDay.startOf(date, zone) + 12 * 3_600_000L

    private fun <T> Outcome<T>.value(): T = when (this) {
        is Outcome.Ok -> value
        is Outcome.Fail -> throw AssertionError("expected Ok, got $reason")
    }

    @Test
    fun closingAddsTheFloatToTheExpectedCash() = runBlocking {
        val today = dayNow()
        val day = today.minusDays(1)
        time.wall = noonOf(day)
        openings.setOpeningCash(day, Money(50_000L)).value()
        time.wall = noonOf(today)

        val closing = closings.close(day, zone, Money(48_000L), null).value()

        assertEquals(50_000L, closing.openingCashMinor)
        assertEquals(50_000L, closing.expectedCashMinor)
        assertEquals(48_000L, closing.actualCashMinor)
        assertEquals(-2_000L, closing.differenceMinor)
    }

    @Test
    fun expectedCashIsOpeningPlusCashMinusExpenses() = runBlocking {
        val today = dayNow()
        val day = today.minusDays(1)
        time.wall = noonOf(day)
        openings.setOpeningCash(day, Money(50_000L)).value()
        expenses.add(ExpenseDraft(ExpenseCategory.ELECTRICITY, 10_000L, null)).value()
        time.wall = noonOf(today)

        val closing = closings.close(day, zone, Money(40_000L), null).value()

        // 500.00 in the drawer at opening, 100.00 spent during the day: 400.00 expected.
        assertEquals(50_000L, closing.openingCashMinor)
        assertEquals(40_000L, closing.expectedCashMinor)
        assertEquals(0L, closing.differenceMinor)
    }

    @Test
    fun aDayWithNoFloatBehavesExactlyAsBefore() = runBlocking {
        val today = dayNow()
        time.wall = noonOf(today)

        val closing = closings.close(today.minusDays(1), zone, Money(12_000L), null).value()

        assertEquals(0L, closing.openingCashMinor)
        assertEquals(0L, closing.expectedCashMinor)
        assertEquals(12_000L, closing.differenceMinor)
    }

    @Test
    fun yesterdaysFloatNeverCountsForAnotherDay() = runBlocking {
        val today = dayNow()
        val yesterday = today.minusDays(1)
        val dayBefore = today.minusDays(2)
        time.wall = noonOf(yesterday)
        openings.setOpeningCash(yesterday, Money(50_000L)).value()
        time.wall = noonOf(today)

        val other = closings.close(dayBefore, zone, Money(7_000L), null).value()
        assertEquals(0L, other.openingCashMinor)
        assertEquals(0L, other.expectedCashMinor)

        val own = closings.close(yesterday, zone, Money(50_000L), null).value()
        assertEquals(50_000L, own.openingCashMinor)
        assertEquals(50_000L, own.expectedCashMinor)
    }

    @Test
    fun theFloatCanBeCorrectedAndNeverGoesNegative() = runBlocking {
        val day = dayNow().minusDays(1)
        time.wall = noonOf(day)
        openings.setOpeningCash(day, Money(50_000L)).value()
        openings.setOpeningCash(day, Money(60_000L)).value()
        assertEquals(60_000L, openings.openingCashMinor(day))

        val refused = openings.setOpeningCash(day, Money(-1L))
        assertEquals(FailReason.INVALID_INPUT, (refused as Outcome.Fail).reason)
        assertEquals(60_000L, openings.openingCashMinor(day))
    }

    @Test
    fun aClosedDaysOpeningFloatCannotBeChangedSilently(): Unit = runBlocking {
        val today = dayNow()
        val day = today.minusDays(1)
        time.wall = noonOf(day)
        openings.setOpeningCash(day, Money(50_000L)).value()
        time.wall = noonOf(today)
        closings.close(day, zone, Money(48_000L), null).value()

        val refused = openings.setOpeningCash(day, Money(99_000L))

        assertEquals(FailReason.ALREADY_CLOSED, (refused as Outcome.Fail).reason)
        assertEquals(50_000L, openings.openingCashMinor(day))
        // The closing snapshot and the opening record still agree.
        assertEquals(50_000L, closings.forDate(day)!!.openingCashMinor)
    }

    @Test
    fun aClosedDayWithNoFloatCannotGainOneEither(): Unit = runBlocking {
        val today = dayNow()
        val day = today.minusDays(1)
        time.wall = noonOf(today)
        closings.close(day, zone, Money(1_000L), null).value()

        val refused = openings.setOpeningCash(day, Money(5_000L))

        assertEquals(FailReason.ALREADY_CLOSED, (refused as Outcome.Fail).reason)
        assertEquals(null, openings.get(day))
    }

    @Test
    fun reopeningAllowsTheFloatToChangeAndTheNextClosingTakesTheNewSnapshot(): Unit = runBlocking {
        val today = dayNow()
        val day = today.minusDays(1)
        time.wall = noonOf(day)
        openings.setOpeningCash(day, Money(50_000L)).value()
        time.wall = noonOf(today)
        closings.close(day, zone, Money(48_000L), null).value()

        closings.reopen(day, "wrong float").value()
        openings.setOpeningCash(day, Money(60_000L)).value()
        val second = closings.close(day, zone, Money(60_000L), null).value()

        assertEquals(60_000L, openings.openingCashMinor(day))
        assertEquals(60_000L, second.openingCashMinor)
        assertEquals(60_000L, second.expectedCashMinor)
        assertEquals(0L, second.differenceMinor)
    }

    @Test
    fun floatChangesAreAuditedWithTheFigureTheyReplaced(): Unit = runBlocking {
        val day = dayNow().minusDays(1)
        time.wall = noonOf(day)
        openings.setOpeningCash(day, Money(50_000L)).value()
        openings.setOpeningCash(day, Money(60_000L)).value()

        val details = db.auditDao().all().filter { it.action == AuditAction.DAY_OPENED }.map { it.detail.orEmpty() }

        assertEquals(2, details.size)
        assertTrue(details.any { it.contains("opening=50000") && it.contains("previous=none") })
        assertTrue(details.any { it.contains("opening=60000") && it.contains("previous=50000") })
    }
}
