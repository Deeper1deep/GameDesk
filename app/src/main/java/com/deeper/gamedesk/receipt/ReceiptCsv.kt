package com.deeper.gamedesk.receipt

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.ui.common.Formatting

/** The Arabic column headers of the CSV export, resolved by the caller from string resources. */
data class ReceiptCsvHeaders(
    val date: String,
    val kind: String,
    val reference: String,
    val customer: String,
    val subtotal: String,
    val discount: String,
    val tip: String,
    val total: String,
    val paymentMethod: String,
)

/**
 * CSV rows for a list of receipts: one row per receipt plus a header row, UTF-8 with a BOM
 * (the returned text starts with U+FEFF so a spreadsheet opens it as UTF-8), RFC 4180
 * quoting (a field containing a comma, a quote, or a line break is wrapped in double quotes
 * and inner quotes are doubled), CRLF line endings. Amounts are plain whole pounds, no
 * grouping and no symbol, so a spreadsheet reads them as numbers.
 */
fun receiptCsv(
    receipts: List<ReceiptModel>,
    headers: ReceiptCsvHeaders,
    kindLabel: (ReceiptKind) -> String,
    paymentMethodLabel: (PaymentMethod?) -> String,
): String {
    val rows = mutableListOf(
        listOf(
            headers.date,
            headers.kind,
            headers.reference,
            headers.customer,
            headers.subtotal,
            headers.discount,
            headers.tip,
            headers.total,
            headers.paymentMethod,
        ),
    )
    receipts.forEach { receipt ->
        rows += listOf(
            Formatting.dateTime(receipt.dateTimeMillis),
            kindLabel(receipt.kind),
            receipt.reference,
            receipt.customerName ?: "",
            wholePounds(receipt.subtotal),
            wholePounds(receipt.discount),
            wholePounds(receipt.tip),
            wholePounds(receipt.total),
            paymentMethodLabel(receipt.paymentMethod),
        )
    }
    return "\uFEFF" + rows.joinToString("\r\n") { row -> row.joinToString(",") { escape(it) } } + "\r\n"
}

/** Whole pounds, half up, as a plain integer: "53" for 5250 minor. No grouping, no symbol. */
private fun wholePounds(amount: Money): String {
    val minor = amount.minor
    val rounded = if (minor < 0) -((-minor + Money.MINOR_PER_MAJOR / 2) / Money.MINOR_PER_MAJOR)
    else (minor + Money.MINOR_PER_MAJOR / 2) / Money.MINOR_PER_MAJOR
    return rounded.toString()
}

private fun escape(field: String): String {
    if (field.none { it == ',' || it == '"' || it == '\n' || it == '\r' }) return field
    return "\"" + field.replace("\"", "\"\"") + "\""
}
