package com.deeper.gamedesk.ui

import com.deeper.gamedesk.ui.reports.PeriodMode
import com.deeper.gamedesk.ui.reports.PeriodSelection
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportPeriodTest {

    private val day = 24 * 3_600_000L
    private val today = LocalDate.of(2026, 12, 10)

    @Test
    fun aDayIsOneCalendarDay() {
        val selection = PeriodSelection(PeriodMode.DAY, today)
        assertEquals(today, selection.startDate)
        assertEquals(today, selection.endDate)
        val (from, to) = selection.range(ZoneOffset.UTC)
        assertEquals(day, to - from)
    }

    @Test
    fun lastSevenDaysEndOnTheAnchorDay() {
        val selection = PeriodSelection(PeriodMode.LAST_7_DAYS, today)
        assertEquals(LocalDate.of(2026, 12, 4), selection.startDate)
        assertEquals(today, selection.endDate)
        val (from, to) = selection.range(ZoneOffset.UTC)
        assertEquals(7 * day, to - from)
    }

    @Test
    fun aMonthCoversTheWholeCalendarMonth() {
        val leap = PeriodSelection(PeriodMode.MONTH, LocalDate.of(2028, 2, 15))
        assertEquals(LocalDate.of(2028, 2, 1), leap.startDate)
        assertEquals(LocalDate.of(2028, 2, 29), leap.endDate)
        val plain = PeriodSelection(PeriodMode.MONTH, LocalDate.of(2027, 2, 10))
        assertEquals(LocalDate.of(2027, 2, 28), plain.endDate)
    }

    @Test
    fun stepsMoveByTheLengthOfThePeriodAndNeverPastToday() {
        val dayMode = PeriodSelection(PeriodMode.DAY, today)
        assertEquals(today.minusDays(1), dayMode.shifted(-1, today).anchor)
        assertEquals(today, dayMode.shifted(1, today).anchor) // clamped, nothing in the future

        val week = PeriodSelection(PeriodMode.LAST_7_DAYS, today)
        assertEquals(today.minusDays(7), week.shifted(-1, today).anchor)
        assertEquals(today, week.shifted(1, today).anchor)

        val month = PeriodSelection(PeriodMode.MONTH, LocalDate.of(2026, 3, 31))
        assertEquals(LocalDate.of(2026, 2, 28), month.shifted(-1, today).anchor)
        val thisMonth = PeriodSelection(PeriodMode.MONTH, LocalDate.of(2026, 11, 15))
        assertEquals(today, thisMonth.shifted(1, today).anchor) // Dec 15 is after today: clamped
    }

    @Test
    fun forwardIsOnlyPossibleWhenThePeriodIsOver() {
        assertFalse(PeriodSelection(PeriodMode.DAY, today).canGoForward(today))
        assertTrue(PeriodSelection(PeriodMode.DAY, today.minusDays(1)).canGoForward(today))
        assertFalse(PeriodSelection(PeriodMode.MONTH, today).canGoForward(today)) // current month
        assertTrue(PeriodSelection(PeriodMode.MONTH, LocalDate.of(2026, 11, 15)).canGoForward(today))
    }

    @Test
    fun aCustomRangeIsOrderedAndDoesNotMove() {
        val selection = PeriodSelection(PeriodMode.DAY, today)
            .withCustomRange(LocalDate.of(2026, 12, 8), LocalDate.of(2026, 12, 5))
        assertEquals(PeriodMode.CUSTOM, selection.mode)
        assertEquals(LocalDate.of(2026, 12, 5), selection.startDate)
        assertEquals(LocalDate.of(2026, 12, 8), selection.endDate)
        val (from, to) = selection.range(ZoneOffset.UTC)
        assertEquals(4 * day, to - from) // both end days included
        assertEquals(selection, selection.shifted(1, today))
        assertFalse(selection.canGoForward(today))
    }
}
