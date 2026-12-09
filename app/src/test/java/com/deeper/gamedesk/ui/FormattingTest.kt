package com.deeper.gamedesk.ui

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.ui.common.Formatting
import org.junit.Assert.assertEquals
import org.junit.Test

class FormattingTest {

    @Test
    fun moneyShowsWholePoundsOnly() {
        assertEquals("45", Formatting.money(Money(4_500)))
        assertEquals("46", Formatting.money(Money(4_550))) // 45.50 rounds up
        assertEquals("45", Formatting.money(Money(4_549))) // 45.49 rounds down
        assertEquals("0", Formatting.money(Money(49)))
        assertEquals("1", Formatting.money(Money(50))) // 0.50 rounds up
        assertEquals("0", Formatting.money(Money.ZERO))
    }

    @Test
    fun moneyGroupsThousands() {
        assertEquals("1,250", Formatting.money(Money(125_000)))
        assertEquals("1,234,568", Formatting.money(Money(123_456_789))) // .89 rounds up
        assertEquals("999", Formatting.money(Money(99_900)))
    }

    @Test
    fun moneyHandlesNegativeAmounts() {
        assertEquals("-13", Formatting.money(Money(-1_250))) // -12.50 rounds to -13
        assertEquals("-12", Formatting.money(Money(-1_249)))
    }

    @Test
    fun moneyWithSymbolAppendsTheSymbol() {
        assertEquals("45 ج.م", Formatting.moneyWithSymbol(Money(4_500), "ج.م"))

    }

    @Test
    fun durationIsHoursMinutesSeconds() {
        assertEquals("00:00:00", Formatting.duration(0))
        assertEquals("00:01:05", Formatting.duration(65_000))
        assertEquals("01:30:00", Formatting.duration(90 * 60_000L))
        assertEquals("26:00:00", Formatting.duration(26 * 3_600_000L))
        assertEquals("100:00:01", Formatting.duration(100 * 3_600_000L + 1_000))
    }

    @Test
    fun durationNeverGoesNegative() {
        assertEquals("00:00:00", Formatting.duration(-5_000))
    }

    @Test
    fun partialSecondsAreTruncated() {
        assertEquals("00:00:01", Formatting.duration(1_999))
    }
}
