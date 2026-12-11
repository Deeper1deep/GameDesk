package com.deeper.gamedesk.receipt

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.ui.common.Formatting

/**
 * The Arabic labels of a receipt, resolved by the caller from string resources so this file
 * stays pure Kotlin and JVM-testable. [paymentMethodLabel] is passed separately because it
 * depends on the receipt's own payment method, not on fixed text.
 */
data class ReceiptLabels(
    val sessionTitle: String,
    val saleTitle: String,
    val subtotal: String,
    val discount: String,
    val tip: String,
    val total: String,
    val paymentMethod: String,
    val customer: String,
    val points: String,
)

/**
 * The receipt as Arabic text lines, right-to-left by content, whole pounds only. The shop
 * name, discount, tip, payment method, and customer lines are printed only when they carry
 * something: a blank shop name, a zero discount or tip, no payment yet, or no customer name
 * all leave their line out. The caller joins the lines with "\n" for display or sharing; the
 * PDF renderer draws them one by one, right-aligned.
 */
fun receiptText(
    model: ReceiptModel,
    labels: ReceiptLabels,
    paymentMethodLabel: String?,
    symbol: String,
): List<String> {
    fun money(amount: Money): String = Formatting.moneyWithSymbol(amount, symbol)
    val lines = mutableListOf<String>()
    lines += if (model.kind == ReceiptKind.SESSION) labels.sessionTitle else labels.saleTitle
    if (model.shopName.isNotBlank()) lines += model.shopName
    lines += Formatting.dateTime(model.dateTimeMillis)
    lines += model.reference
    lines += ""
    model.lines.forEach { line ->
        val label = if (line.quantity > 1) "${line.label} ×${line.quantity}" else line.label
        lines += "$label: ${money(line.amount)}"
    }
    lines += "${labels.subtotal}: ${money(model.subtotal)}"
    if (model.discount.isPositive) lines += "${labels.discount}: ${money(model.discount)}"
    if (model.tip.isPositive) lines += "${labels.tip}: ${money(model.tip)}"
    lines += "${labels.total}: ${money(model.total)}"
    if (paymentMethodLabel != null) lines += "${labels.paymentMethod}: $paymentMethodLabel"
    if (!model.customerName.isNullOrBlank()) lines += "${labels.customer}: ${model.customerName}"
    if (model.points != null) lines += "${labels.points}: ${model.points}"
    return lines
}
