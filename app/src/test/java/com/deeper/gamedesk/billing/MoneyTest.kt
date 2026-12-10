package com.deeper.gamedesk.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MoneyTest {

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
