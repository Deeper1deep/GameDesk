package com.deeper.gamedesk.data.repo

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod

/**
 * Everything the owner needs to know about a period, from [fromWall] (inclusive) to [toWall]
 * (exclusive). Each figure has exactly one source, so nothing is counted twice:
 *  - sales and play revenue belong to the day a session ENDED (or a sale was made),
 *  - collected money belongs to the day the payment was RECORDED,
 *  - [outstanding] is what is still unpaid on the sessions and sales of the period.
 * Sessions that are still open are only counted in [openSessions]; they enter the figures on the
 * day they end.
 */
data class PeriodReport(
    val fromWall: Long,
    val toWall: Long,
    val sessionsCount: Int,
    val activeMillis: Long,
    val playRevenue: Money,
    /** Products sold on finished sessions, before any discount. */
    val sessionItemsRevenue: Money,
    val sessionDiscounts: Money,
    val salesCount: Int,
    /** Stand-alone sales, before any discount. */
    val salesGross: Money,
    val salesDiscounts: Money,
    val collectedByMethod: Map<PaymentMethod, Money>,
    /** Change customers chose to leave as a tip instead of taking it back. */
    val tips: Money,
    val outstanding: Money,
    val expenses: Money,
    val openSessions: Int,
) {
    val productsRevenue: Money get() = sessionItemsRevenue + salesGross

    val grossSales: Money get() = playRevenue + productsRevenue

    val discounts: Money get() = sessionDiscounts + salesDiscounts

    /** What customers were charged in the period (after discounts), paid or not. */
    val totalSales: Money get() = grossSales - discounts

    /** Everything the shop earned: what customers were charged plus tips they left. */
    val totalRevenue: Money get() = totalSales + tips

    /** Money actually received in the period, by any method. */
    val collected: Money get() = collectedByMethod.values.fold(Money.ZERO) { sum, value -> sum + value }

    val collectedCash: Money get() = collectedByMethod[PaymentMethod.CASH] ?: Money.ZERO

    /** Money received minus money spent. Can be negative. */
    val netCashFlow: Money get() = collected - expenses

    /** What should be in the drawer: cash received minus expenses (all expenses are taken as paid in cash). */
    val expectedCash: Money get() = collectedCash - expenses
}
