package com.deeper.gamedesk.billing

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** [CurrencyUtils]: two-decimal EGP entry, parsing, and "100.00 ج.م" formatting. Pure JVM. */
@RunWith(JUnit4::class)
class CurrencyUtilsTest {

    @Test
    fun parse_wholePounds() {
        assertEquals(10_000L, CurrencyUtils.parseToMinor("100"))
        assertEquals(0L, CurrencyUtils.parseToMinor("0"))
        assertEquals(1L, CurrencyUtils.parseToMinor("0.01"))
    }

    @Test
    fun parse_oneOrTwoDecimals() {
        assertEquals(10_050L, CurrencyUtils.parseToMinor("100.5"))
        assertEquals(10_050L, CurrencyUtils.parseToMinor("100.50"))
        assertEquals(125_075L, CurrencyUtils.parseToMinor("1,250.75"))
    }

    @Test
    fun parse_arabicIndicDigitsAndSeparator() {
        assertEquals(125_075L, CurrencyUtils.parseToMinor("١٢٥٠.٧٥"))
        assertEquals(10_050L, CurrencyUtils.parseToMinor("100٫50"))
        assertEquals(10_050L, CurrencyUtils.parseToMinor("١٠٠.٥٠"))
    }

    @Test
    fun parse_trimsSurroundingWhitespace() {
        assertEquals(10_050L, CurrencyUtils.parseToMinor("  100.50  "))
    }

    @Test
    fun parse_rejectsBlankNonNumericAndNegative() {
        assertNull(CurrencyUtils.parseToMinor(""))
        assertNull(CurrencyUtils.parseToMinor("   "))
        assertNull(CurrencyUtils.parseToMinor("abc"))
        assertNull(CurrencyUtils.parseToMinor("10.00.5"))
        assertNull(CurrencyUtils.parseToMinor("-5"))
        assertNull(CurrencyUtils.parseToMinor("+5"))
        assertNull(CurrencyUtils.parseToMinor("1e3"))
    }

    @Test
    fun parse_rejectsMoreThanTwoDecimals() {
        assertNull(CurrencyUtils.parseToMinor("100.555"))
        assertNull(CurrencyUtils.parseToMinor("0.001"))
    }

    @Test
    fun parse_rejectsOverflow() {
        assertNull(CurrencyUtils.parseToMinor("99999999999999999.99"))
    }

    @Test
    fun conversion_piastresAndEgp() {
        assertEquals(BigDecimal("100.50"), CurrencyUtils.toMajor(10_050))
        assertEquals(BigDecimal("0.01"), CurrencyUtils.toMajor(1))
        assertEquals(25_050L, CurrencyUtils.fromMajor(BigDecimal("250.50")))
        assertEquals(0L, CurrencyUtils.fromMajor(BigDecimal("0.00")))
        assertNull(CurrencyUtils.fromMajor(BigDecimal("250.505")))
        assertNull(CurrencyUtils.fromMajor(BigDecimal("-1.00")))
    }

    @Test
    fun format_twoDecimalsWithGrouping() {
        assertEquals("100.00 ج.م", CurrencyUtils.format(10_000))
        assertEquals("250.50 ج.م", CurrencyUtils.format(25_050))
        assertEquals("1,250.75 ج.م", CurrencyUtils.format(125_075))
        assertEquals("0.00 ج.م", CurrencyUtils.format(0))
        assertEquals("0.01 ج.م", CurrencyUtils.format(1))
        assertEquals("1,000,000.00 ج.م", CurrencyUtils.format(100_000_000))
        assertEquals("-5.00 ج.م", CurrencyUtils.format(-500))
    }

    @Test
    fun format_moneyOverloadMatchesLong() {
        assertEquals(CurrencyUtils.format(10_000), CurrencyUtils.format(Money(10_000)))
    }

    @Test
    fun format_customSymbol() {
        assertEquals("100.00 EGP", CurrencyUtils.format(10_000, "EGP"))
    }
}
