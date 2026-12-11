package com.deeper.gamedesk.billing

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The loyalty rule (see [Loyalty]): one point per whole pound actually paid on a
 * completed session or sale. Tips never earn, voided or unpaid amounts never earn,
 * and spending points never goes below zero.
 */
class LoyaltyTest {

    // ---- earned -----------------------------------------------------------------

    @Test
    fun earned_zeroAndNegativeAmountsEarnNothing() {
        assertEquals(0, Loyalty.earned(0))
        assertEquals(0, Loyalty.earned(-100))
    }

    @Test
    fun earned_exactlyOnePoundEarnsOnePoint() {
        assertEquals(1, Loyalty.earned(100))
    }

    @Test
    fun earned_amountBelowHalfAPoundRoundsDown() {
        assertEquals(0, Loyalty.earned(49))
        assertEquals(5, Loyalty.earned(549))
    }

    @Test
    fun earned_halfAPoundRoundsUp() {
        // Half-up, matching the app's whole-pound billing rule: 52.50 earns 53.
        assertEquals(53, Loyalty.earned(5250))
        assertEquals(1, Loyalty.earned(50))
    }

    @Test
    fun earned_boundaryJustBelowHalfAPound() {
        assertEquals(52, Loyalty.earned(5249))
    }

    @Test
    fun earned_largeAmountsEarnProportionally() {
        assertEquals(1234, Loyalty.earned(123_450))
        assertEquals(1235, Loyalty.earned(123_449))
    }

    @Test
    fun earned_hugeAmountCapsAtIntMaxInsteadOfOverflowing() {
        assertEquals(Int.MAX_VALUE, Loyalty.earned(Long.MAX_VALUE))
    }

    // ---- afterSpend ---------------------------------------------------------------

    @Test
    fun afterSpend_normalSpendSubtracts() {
        assertEquals(70, Loyalty.afterSpend(100, 30))
    }

    @Test
    fun afterSpend_exactBalanceSpendsToZero() {
        assertEquals(0, Loyalty.afterSpend(100, 100))
    }

    @Test
    fun afterSpend_overspendClampsAtZero() {
        // Spending more than the balance spends only what is there.
        assertEquals(0, Loyalty.afterSpend(30, 100))
        assertEquals(0, Loyalty.afterSpend(0, 50))
    }

    @Test
    fun afterSpend_zeroOrNegativeSpendChangesNothing() {
        assertEquals(100, Loyalty.afterSpend(100, 0))
        assertEquals(100, Loyalty.afterSpend(100, -10))
    }

    @Test
    fun afterSpend_negativeBalanceIsCoercedToZero() {
        assertEquals(0, Loyalty.afterSpend(-5, 10))
    }
}
