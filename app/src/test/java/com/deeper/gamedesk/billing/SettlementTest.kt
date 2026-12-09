package com.deeper.gamedesk.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SettlementTest {

    @Test
    fun noPaymentMeansUnpaidAndFullDebt() {
        val s = Settlement.of(Money.ofMajor(50), emptyList())
        assertEquals(PaymentStatus.UNPAID, s.status)
        assertEquals(5_000L, s.remaining.minor)
    }

    @Test
    fun partialPaymentLeavesADebt() {
        val s = Settlement.of(Money.ofMajor(50), listOf(Money.ofMajor(20)))
        assertEquals(PaymentStatus.PARTIAL, s.status)
        assertEquals(3_000L, s.remaining.minor)
    }

    @Test
    fun multiplePaymentsAddUpAndCanSettleTheDebtLater() {
        var s = Settlement.of(Money.ofMajor(50), listOf(Money.ofMajor(20), Money.ofMajor(10)))
        assertEquals(2_000L, s.remaining.minor)
        s = s.withPayment(Money.ofMajor(20))
        assertEquals(PaymentStatus.PAID, s.status)
        assertEquals(0L, s.remaining.minor)
    }

    @Test

    fun overpaymentSettlesTheBillAndShowsChange() {
        val s = Settlement.of(Money.ofMajor(50), listOf(Money.ofMajor(60)))
        assertEquals(PaymentStatus.PAID, s.status)
        assertEquals(0L, s.remaining.minor)
        assertEquals(1_000L, s.change.minor)

        val later = Settlement.of(Money.ofMajor(50), listOf(Money.ofMajor(40))).withPayment(Money.ofMajor(20))
        assertEquals(PaymentStatus.PAID, later.status)
        assertEquals(0L, later.remaining.minor)
        assertEquals(1_000L, later.change.minor)
    }

    @Test
    fun zeroOrNegativePaymentsAreRejected() {
        val s = Settlement.of(Money.ofMajor(50), emptyList())
        assertThrows(IllegalArgumentException::class.java) { s.withPayment(Money.ZERO) }
        assertThrows(IllegalArgumentException::class.java) { s.withPayment(Money(-100)) }
    }

    @Test
    fun aFreeBillIsAlreadyPaid() {
        assertEquals(PaymentStatus.PAID, Settlement.of(Money.ZERO, emptyList()).status)
    }
}
