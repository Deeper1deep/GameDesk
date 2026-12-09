package com.deeper.gamedesk.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MoneyTest {

    @Test
    fun parsesPlainAndDecimalNumbers() {
        assertEquals(3_000L, Money.parse("30")!!.minor)
        assertEquals(3_050L, Money.parse("30.5")!!.minor)
        assertEquals(3_005L, Money.parse("30.05")!!.minor)
        assertEquals(0L, Money.parse("0")!!.minor)
    }

    @Test
    fun parsesArabicIndicDigitsAndSeparator() {
        assertEquals(3_000L, Money.parse("٣٠")!!.minor)
        assertEquals(3_050L, Money.parse("٣٠٫٥")!!.minor)
    }

    @Test
    fun roundsExtraDecimalsHalfUp() {
        assertEquals(1L, Money.parse("0.005")!!.minor)
        assertEquals(0L, Money.parse("0.004")!!.minor)
    }

    @Test
    fun rejectsInvalidInput() {
        assertNull(Money.parse(""))

        assertNull(Money.parse("abc"))
        assertNull(Money.parse("-5"))
        assertNull(Money.parse("1,000")) // ambiguous separator
        assertNull(Money.parse("1.2.3"))
        assertNull(Money.parse("99999999999999999999"))
    }

    @Test
    fun parsesWholePoundsOnly() {
        assertEquals(24_000L, Money.parseWholeMajor("240")!!.minor)
        assertEquals(3_000L, Money.parseWholeMajor("٣٠")!!.minor)
        assertEquals(0L, Money.parseWholeMajor("0")!!.minor)
        assertNull(Money.parseWholeMajor("30.5"))
        assertNull(Money.parseWholeMajor(""))
        assertNull(Money.parseWholeMajor("-5"))
        assertNull(Money.parseWholeMajor("abc"))
        assertNull(Money.parseWholeMajor("99999999999999999999"))
    }

    @Test
    fun arithmeticIsExactAndOverflowChecked() {
        assertEquals(1_550L, (Money(1_000) + Money(550)).minor)
        assertEquals(450L, (Money(1_000) - Money(550)).minor)
        assertEquals(3_000L, (Money(1_000) * 3).minor)
        assertThrows(ArithmeticException::class.java) { Money(Long.MAX_VALUE) + Money(1) }
    }
}
