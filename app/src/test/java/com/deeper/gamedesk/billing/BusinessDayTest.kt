package com.deeper.gamedesk.billing

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class BusinessDayTest {

    private val cairo = ZoneId.of("Africa/Cairo")

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int) =
        ZonedDateTime.of(y, m, d, h, min, 0, 0, cairo).toInstant().toEpochMilli()

    @Test
    fun justBeforeAndJustAfterMidnightFallOnDifferentDays() {
        assertEquals(LocalDate.of(2026, 3, 10), BusinessDay.dateOf(at(2026, 3, 10, 23, 59), cairo))
        assertEquals(LocalDate.of(2026, 3, 11), BusinessDay.dateOf(at(2026, 3, 11, 0, 1), cairo))
    }

    @Test
    fun dayRangeIsHalfOpenAndContiguous() {
        val d = LocalDate.of(2026, 3, 10)
        val start = BusinessDay.startOf(d, cairo)
        val end = BusinessDay.endExclusiveOf(d, cairo)
        assertEquals(start, at(2026, 3, 10, 0, 0))
        assertEquals(end, BusinessDay.startOf(d.plusDays(1), cairo))
        assertEquals(d, BusinessDay.dateOf(end - 1, cairo))
        assertEquals(d.plusDays(1), BusinessDay.dateOf(end, cairo))
    }


    @Test
    fun aSessionLongerThanADayIsReportedOnTheDayItEnds() {
        val ended = at(2026, 3, 12, 2, 0)
        assertEquals(LocalDate.of(2026, 3, 12), BusinessDay.revenueDate(ended, cairo))
    }
}
