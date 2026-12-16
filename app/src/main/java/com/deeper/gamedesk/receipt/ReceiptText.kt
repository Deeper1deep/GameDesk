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
    // Invoice layout labels. Blank means "leave that piece out", so callers that only need the
    // plain text lines (and the existing tests) are unaffected.
    val itemHeader: String = "",
    val quantityHeader: String = "",
    val amountHeader: String = "",
    val dateLabel: String = "",
    val sessionReferenceLabel: String = "",
    val saleReferenceLabel: String = "",
    val thanks: String = "",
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

/** One item row of the invoice: the label, its quantity, and the line amount already formatted. */
data class InvoiceRow(val label: String, val quantity: Int, val amount: String)

/** A label/value pair of the invoice (a summary line, a meta field, a detail). */
data class InvoiceField(val label: String, val value: String)

/**
 * The receipt arranged for the invoice layout. Both the on-screen preview and the PDF are drawn
 * from this one structure, so they can never disagree. It carries only values already on the
 * [ReceiptModel] (formatted the same way as [receiptText]); nothing is calculated here.
 */
data class InvoiceContent(
    val title: String,
    val shopName: String,
    /** Date and reference, in reading order. */
    val meta: List<InvoiceField>,
    val customer: InvoiceField?,
    val itemHeader: String,
    val quantityHeader: String,
    val amountHeader: String,
    val rows: List<InvoiceRow>,
    /** Subtotal, then discount and tip when positive. */
    val summary: List<InvoiceField>,
    val total: InvoiceField,
    /** Payment method and points, only when present. */
    val details: List<InvoiceField>,
    val thanks: String,
)

fun invoiceContent(
    model: ReceiptModel,
    labels: ReceiptLabels,
    paymentMethodLabel: String?,
    symbol: String,
): InvoiceContent {
    fun money(amount: Money): String = Formatting.moneyWithSymbol(amount, symbol)
    val session = model.kind == ReceiptKind.SESSION
    val meta = buildList {
        add(InvoiceField(labels.dateLabel, Formatting.dateTime(model.dateTimeMillis)))
        add(
            InvoiceField(
                if (session) labels.sessionReferenceLabel else labels.saleReferenceLabel,
                model.reference,
            ),
        )
    }
    val summary = buildList {
        add(InvoiceField(labels.subtotal, money(model.subtotal)))
        if (model.discount.isPositive) add(InvoiceField(labels.discount, money(model.discount)))
        if (model.tip.isPositive) add(InvoiceField(labels.tip, money(model.tip)))
    }
    val details = buildList {
        if (paymentMethodLabel != null) add(InvoiceField(labels.paymentMethod, paymentMethodLabel))
        if (model.points != null) add(InvoiceField(labels.points, model.points.toString()))
    }
    return InvoiceContent(
        title = if (session) labels.sessionTitle else labels.saleTitle,
        shopName = model.shopName,
        meta = meta,
        customer = model.customerName?.takeIf { it.isNotBlank() }
            ?.let { InvoiceField(labels.customer, it) },
        itemHeader = labels.itemHeader,
        quantityHeader = labels.quantityHeader,
        amountHeader = labels.amountHeader,
        rows = model.lines.map { InvoiceRow(it.label, it.quantity, money(it.amount)) },
        summary = summary,
        total = InvoiceField(labels.total, money(model.total)),
        details = details,
        thanks = labels.thanks,
    )
}
