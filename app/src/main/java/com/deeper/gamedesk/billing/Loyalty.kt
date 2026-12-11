package com.deeper.gamedesk.billing

/**
 * Loyalty points, in one place so every path that earns or spends them agrees.
 *
 * Earning: one point per whole pound of the bill-applied amount actually paid on a
 * completed session or sale. "Bill-applied" is the part of a payment that pays down
 * the bill ([Payment.amountMinor] minus [Payment.tipMinor]): a tip is money the
 * customer chose to leave, not a purchase, so it never earns points. The whole
 * pounds are rounded half-up, the same whole-pounds rule the bill itself follows —
 * a payment of 52.50 earns 53 points, because the customer actually paid 53 whole
 * pounds. A payment that is voided earns nothing: the caller only ever awards for
 * a payment that is live at the time, and the void path takes the points back.
 * Unpaid amounts earn nothing, because no payment ever happened for them.
 *
 * Spending: a balance never goes below zero. Spending more points than the balance
 * holds spends only what is there — the balance lands at zero, not in debt.
 *
 * Pure Kotlin: no database, no clock, no Android. Every rule here has a unit test.
 */
object Loyalty {

    /**
     * Points earned by one payment of [billAppliedMinor] (minor units, tip already
     * excluded). Zero or negative amounts earn nothing.
     */
    fun earned(billAppliedMinor: Long): Int {
        if (billAppliedMinor <= 0L) return 0
        // Whole pounds, half-up, without any addition that could overflow: 5250 minor
        // (52.50) -> 52 whole pounds + 50 remainder -> 53 points.
        val whole = billAppliedMinor / Money.MINOR_PER_MAJOR
        val remainder = billAppliedMinor % Money.MINOR_PER_MAJOR
        val rounded = if (remainder >= Money.MINOR_PER_MAJOR / 2) whole + 1 else whole
        return rounded.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * The balance after spending [spend] points from [balance]. Never below zero.
     * A non-positive spend changes nothing.
     */
    fun afterSpend(balance: Int, spend: Int): Int {
        if (spend <= 0 || balance <= 0) return balance.coerceAtLeast(0)
        return (balance - spend).coerceAtLeast(0)
    }
}
