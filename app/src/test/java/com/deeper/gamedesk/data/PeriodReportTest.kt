package com.deeper.gamedesk.data

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.repo.PeriodReport
import org.junit.Assert.assertEquals
import org.junit.Test

class PeriodReportTest {

    private fun report(
        collected: Map<PaymentMethod, Money> = mapOf(
            PaymentMethod.CASH to Money(3_000),
            PaymentMethod.WALLET to Money(2_500),
        ),
        expenses: Money = Money(1_000),
        tips: Money = Money.ZERO,
    ) = PeriodReport(
        fromWall = 0L,
        toWall = 1L,
        sessionsCount = 1,
        activeMillis = 3_600_000L,
        playRevenue = Money(3_000),
        sessionItemsRevenue = Money(2_000),
        sessionDiscounts = Money(500),
        salesCount = 1,
        salesGross = Money(2_500),
        salesDiscounts = Money.ZERO,
        collectedByMethod = collected,
        tips = tips,
        outstanding = Money(1_500),
        expenses = expenses,
        openSessions = 1,
    )

    @Test
    fun salesFiguresAddUpWithoutCountingAnythingTwice() {
        val r = report()
        assertEquals(4_500L, r.productsRevenue.minor) // 20 on the session + 25 sold alone
        assertEquals(7_500L, r.grossSales.minor)
        assertEquals(500L, r.discounts.minor)
        assertEquals(7_000L, r.totalSales.minor)
    }

    @Test
    fun totalRevenueAddsTipsToTotalSales() {
        val r = report(tips = Money(500))
        assertEquals(7_000L, r.totalSales.minor)
        assertEquals(500L, r.tips.minor)
        assertEquals(7_500L, r.totalRevenue.minor)
    }

    @Test
    fun totalRevenueEqualsTotalSalesWithoutTips() {
        val r = report()
        assertEquals(0L, r.tips.minor)
        assertEquals(r.totalSales.minor, r.totalRevenue.minor)
    }

    @Test
    fun collectedMoneyIsSeparateFromSales() {
        val r = report()
        assertEquals(5_500L, r.collected.minor)
        assertEquals(3_000L, r.collectedCash.minor)
        assertEquals(1_500L, r.outstanding.minor) // sold but not yet collected
    }

    @Test
    fun expectedCashIsCashCollectedMinusExpenses() {
        val r = report()
        assertEquals(2_000L, r.expectedCash.minor)
        assertEquals(4_500L, r.netCashFlow.minor)
    }

    @Test
    fun netCashFlowCanBeNegative() {
        val r = report(collected = mapOf(PaymentMethod.CASH to Money(500)), expenses = Money(2_000))
        assertEquals(-1_500L, r.netCashFlow.minor)
        assertEquals(-1_500L, r.expectedCash.minor)
    }

    @Test
    fun noCollectionMeansZeroCash() {
        val r = report(collected = emptyMap(), expenses = Money.ZERO)
        assertEquals(0L, r.collected.minor)
        assertEquals(0L, r.collectedCash.minor)
        assertEquals(0L, r.expectedCash.minor)
    }
}
