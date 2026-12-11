package com.deeper.gamedesk.receipt

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Payment
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Sale
import com.deeper.gamedesk.data.db.SaleItem
import com.deeper.gamedesk.data.db.Session
import com.deeper.gamedesk.data.db.SessionItem

/** What the receipt is for: a finished play session, or a stand-alone sale. */
enum class ReceiptKind { SESSION, SALE }

/** One priced line of a receipt: a label, how many of it, and the line total (whole pounds). */
data class ReceiptLine(val label: String, val quantity: Int, val amount: Money) {
    init {
        require(quantity > 0) { "receipt line quantity must be positive" }
    }
}

/**
 * One receipt as data, ready to render as text, CSV, or PDF. All money is [Money] (minor
 * units, never Float/Double); the renderers round to whole pounds. [paymentMethod] is the
 * latest non-voided payment, or null when nothing was paid yet. [customerName] is null when
 * the session or sale has no customer name. [points] is the customer's current loyalty
 * balance, or null when the session or sale has no customer record.
 */
data class ReceiptModel(
    val shopName: String,
    val dateTimeMillis: Long,
    val kind: ReceiptKind,
    /** Station name for a session, "#<id>" for a sale. */
    val reference: String,
    val lines: List<ReceiptLine>,
    val subtotal: Money,
    val discount: Money,
    val tip: Money,
    val total: Money,
    val paymentMethod: PaymentMethod?,
    val customerName: String?,
    val points: Int? = null,
) {
    init {
        require(lines.isNotEmpty()) { "a receipt needs at least one line" }
        require(!discount.isNegative) { "discount cannot be negative" }
        require(!tip.isNegative) { "tip cannot be negative" }
    }

    companion object {

        /**
         * A receipt for a finished session. [playLabel] is the already-formatted play line
         * label (e.g. "وقت اللعب 01:30:00"), built by the caller so this stays free of UI
         * strings. Voided lines and lines with quantity 0 are dropped: they were never sold.
         * Only non-voided payments count, for both the tip and the payment method. [total] is the session's
         * stored total; when it is missing (an unfinished row) it is computed as
         * subtotal - discount.
         */
        fun fromSession(
            session: Session,
            stationName: String,
            items: List<SessionItem>,
            payments: List<Payment>,
            playLabel: String,
            shopName: String,
            points: Int? = null,
        ): ReceiptModel {
            val active = payments.filter { it.voidedAtWall == null }
            val lines = buildList {
                add(ReceiptLine(playLabel, 1, Money(session.playChargeMinor ?: 0L)))
                items.filter { it.voidedAtWall == null && it.quantity > 0 }.forEach {
                    add(ReceiptLine(it.productName, it.quantity, Money(it.unitPriceMinor) * it.quantity))
                }
            }
            val subtotal = lines.fold(Money.ZERO) { acc, line -> acc + line.amount }
            val discount = Money(session.discountMinor)
            val tip = active.fold(Money.ZERO) { acc, payment -> acc + Money(payment.tipMinor) }
            val total = session.totalMinor?.let { Money(it) } ?: (subtotal - discount)
            return ReceiptModel(
                shopName = shopName,
                dateTimeMillis = session.endedAtWall ?: session.startedAtWall,
                kind = ReceiptKind.SESSION,
                reference = stationName,
                lines = lines,
                subtotal = subtotal,
                discount = discount,
                tip = tip,
                total = total,
                paymentMethod = active.maxByOrNull { it.paidAtWall }?.method,
                customerName = session.customerName,
                points = points,
            )
        }

        /** A receipt for a completed sale. Same payment rules as [fromSession]. */
        fun fromSale(
            sale: Sale,
            items: List<SaleItem>,
            payments: List<Payment>,
            shopName: String,
            points: Int? = null,
        ): ReceiptModel {
            val active = payments.filter { it.voidedAtWall == null }
            val lines = items.filter { it.quantity > 0 }.map {
                ReceiptLine(it.productName, it.quantity, Money(it.unitPriceMinor) * it.quantity)
            }
            val subtotal = lines.fold(Money.ZERO) { acc, line -> acc + line.amount }
            val discount = Money(sale.discountMinor)
            val tip = active.fold(Money.ZERO) { acc, payment -> acc + Money(payment.tipMinor) }
            return ReceiptModel(
                shopName = shopName,
                dateTimeMillis = sale.createdAtWall,
                kind = ReceiptKind.SALE,
                reference = "#${sale.id}",
                lines = lines,
                subtotal = subtotal,
                discount = discount,
                tip = tip,
                total = Money(sale.totalMinor),
                paymentMethod = active.maxByOrNull { it.paidAtWall }?.method,
                customerName = sale.customerName,
                points = points,
            )
        }
    }
}
