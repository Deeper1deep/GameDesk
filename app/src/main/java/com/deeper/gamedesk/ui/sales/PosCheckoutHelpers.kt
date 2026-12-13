package com.deeper.gamedesk.ui.sales

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Customer

/**
 * What the till shows for the cash the customer handed over. It is only a hint for the cashier:
 * the sale always records exactly what is due, never the amount handed over, so the repository
 * (which refuses overpayment) is not involved.
 */
sealed interface CashChange {
    data object NotEntered : CashChange

    data object Invalid : CashChange

    /** The customer gave enough: [change] goes back to them (zero when it was exact). */
    data class GiveBack(val change: Money) : CashChange

    /** The customer gave too little: [missing] is still to be collected. */
    data class Short(val missing: Money) : CashChange
}

fun cashChange(receivedText: String, due: Money): CashChange {
    if (receivedText.isBlank()) return CashChange.NotEntered
    val received = Money.parseWholeMajor(receivedText) ?: return CashChange.Invalid
    if (!received.isPositive) return CashChange.Invalid
    return if (received >= due) CashChange.GiveBack(received - due) else CashChange.Short(due - received)
}

/**
 * Registered customers that fit what was typed in the name box, so a debt can be linked to a real
 * customer record. Two letters at least, name or phone, a few suggestions only.
 */
fun List<Customer>.matching(query: String, limit: Int = 4): List<Customer> {
    val text = query.trim()
    if (text.length < 2) return emptyList()
    return filter { customer ->
        customer.name.contains(text, ignoreCase = true) || customer.phone?.contains(text) == true
    }.take(limit)
}
