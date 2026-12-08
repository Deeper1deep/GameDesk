package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.billing.Settlement
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.Payment
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.db.Sale
import com.deeper.gamedesk.data.db.SaleItem
import com.deeper.gamedesk.data.db.SaleStatus
import com.deeper.gamedesk.data.db.SessionItem
import com.deeper.gamedesk.data.db.SessionItemsTotal
import kotlinx.coroutines.flow.Flow

data class SaleLine(val productId: Long, val quantity: Int)

data class SalePaymentInput(
    val amount: Money,
    val method: PaymentMethod,
    val reference: String?,
    /** Generated once per sale screen. Sending it twice can never create a second sale. */
    val idempotencyKey: String,
)

data class CompletedSale(val saleId: Long, val total: Money, val paid: Money)

/**
 * Selling products: lines added to a running session (they end up on that session's bill) and
 * stand-alone sales without a play session. Stock is taken atomically; prices are copied onto the
 * line at the moment of sale.
 */
class SalesRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
) {
    private val products = db.productDao()
    private val items = db.sessionItemDao()
    private val sales = db.saleDao()
    private val payments = db.paymentDao()
    private val sessions = db.sessionDao()

    /** Thrown inside a transaction to undo everything already written by it. */
    private class Rollback(val reason: FailReason) : RuntimeException()

    fun observeSessionItems(sessionId: Long): Flow<List<SessionItem>> = items.observeFor(sessionId)

    /** Product totals of every open session, to show the running bill on each station card. */
    fun observeOpenItemTotals(): Flow<List<SessionItemsTotal>> = items.observeOpenTotals()

    fun observeSalesBetween(fromWall: Long, toWall: Long): Flow<List<Sale>> =
        sales.observeBetween(fromWall, toWall)

    fun observeSalesRevenueBetween(fromWall: Long, toWall: Long): Flow<Long> =
        sales.observeRevenueBetween(fromWall, toWall)

    // ---- products on a session -----------------------------------------------------------

    /** Adds [quantity] of a product to a running or paused session. The bill picks it up on finish. */
    suspend fun addToSession(sessionId: Long, productId: Long, quantity: Int): Outcome<Long> {
        if (quantity !in 1..MAX_QUANTITY) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Long>> {
            val session = sessions.get(sessionId)
                ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (session.status == SessionStatus.COMPLETED) {
                return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            }
            val product = products.get(productId)
            if (product == null || !product.active) return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            // Nothing has been written yet, so failing here leaves no trace.
            if (products.takeStock(productId, quantity) != 1) {
                return@withTransaction Outcome.Fail(FailReason.INSUFFICIENT_STOCK)
            }
            val id = items.insert(
                SessionItem(
                    sessionId = sessionId,
                    productId = productId,
                    productName = product.name,
                    unitPriceMinor = product.priceMinor,
                    unitCostMinor = product.costMinor,
                    quantity = quantity,
                    addedAtWall = time.wallMillis(),
                ),
            )
            Outcome.Ok(id)
        }
    }

    /**
     * Cancels a product line of a session that is still open and puts the stock back.
     * After the session is finished its bill is fixed and this is refused.
     */
    suspend fun voidSessionItem(itemId: Long): Outcome<Unit> = db.withTransaction<Outcome<Unit>> {
        val item = items.get(itemId) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        if (item.voidedAtWall != null) return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
        val session = sessions.get(item.sessionId)
            ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        if (session.status == SessionStatus.COMPLETED) {
            return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
        }
        items.update(item.copy(voidedAtWall = time.wallMillis()))
        products.returnStock(item.productId, item.quantity)
        audit.log(
            AuditAction.SESSION_ITEM_VOIDED,
            "session_item",
            itemId,
            "product=${item.productName}; quantity=${item.quantity}; amount=${item.unitPriceMinor * item.quantity}",
        )
        Outcome.Ok(Unit)
    }

    // ---- stand-alone sales ---------------------------------------------------------------

    /**
     * Sells products without a play session. All lines are sold or none are: if one runs short of
     * stock, nothing is taken and nothing is recorded. With a [payment] the sale is collected
     * (fully or partly); without one the whole amount stays as debt.
     */
    suspend fun sell(
        lines: List<SaleLine>,
        customerName: String?,
        discount: Money = Money.ZERO,
        payment: SalePaymentInput? = null,
    ): Outcome<CompletedSale> {
        if (lines.isEmpty() || lines.any { it.quantity !in 1..MAX_QUANTITY } || discount.isNegative) {
            return Outcome.Fail(FailReason.INVALID_INPUT)
        }
        if (payment != null && (!payment.amount.isPositive || payment.idempotencyKey.isBlank())) {
            return Outcome.Fail(FailReason.INVALID_INPUT)
        }
        val wanted = lines.groupBy { it.productId }.map { (productId, group) -> productId to group.sumOf { it.quantity } }

        return try {
            db.withTransaction<Outcome<CompletedSale>> {
                if (payment != null) {
                    val existingSaleId = payments.findByKey(payment.idempotencyKey)?.saleId
                    if (existingSaleId != null) return@withTransaction completedSale(existingSaleId)
                }

                // First look at everything (no writes), so most mistakes fail before any change.
                val resolved = ArrayList<Pair<Product, Int>>()
                var subtotal = Money.ZERO
                for ((productId, quantity) in wanted) {
                    val product = products.get(productId)
                    if (product == null || !product.active) return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
                    resolved += product to quantity
                    subtotal += Money(product.priceMinor) * quantity
                }
                if (discount > subtotal) return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
                val total = subtotal - discount
                if (payment != null && payment.amount > total) {
                    return@withTransaction Outcome.Fail(FailReason.OVERPAYMENT)
                }

                for ((product, quantity) in resolved) {
                    if (products.takeStock(product.id, quantity) != 1) {
                        throw Rollback(FailReason.INSUFFICIENT_STOCK) // undoes the lines already taken
                    }
                }
                val saleId = sales.insert(
                    Sale(
                        createdAtWall = time.wallMillis(),
                        customerName = customerName?.trim()?.takeIf { it.isNotEmpty() },
                        discountMinor = discount.minor,
                        totalMinor = total.minor,
                    ),
                )
                sales.insertItems(
                    resolved.map { (product, quantity) ->
                        SaleItem(
                            saleId = saleId,
                            productId = product.id,
                            productName = product.name,
                            unitPriceMinor = product.priceMinor,
                            unitCostMinor = product.costMinor,
                            quantity = quantity,
                        )
                    },
                )
                var paid = Money.ZERO
                if (payment != null) {
                    payments.insertIgnore(
                        Payment(
                            saleId = saleId,
                            amountMinor = payment.amount.minor,
                            method = payment.method,
                            paidAtWall = time.wallMillis(),
                            reference = payment.reference?.trim()?.takeIf { it.isNotEmpty() },
                            idempotencyKey = payment.idempotencyKey,
                        ),
                    )
                    paid = payment.amount
                    audit.log(AuditAction.PAYMENT_ADDED, "sale", saleId, "amount=${payment.amount.minor}; method=${payment.method}")
                }
                if (discount.isPositive) {
                    audit.log(AuditAction.DISCOUNT_APPLIED, "sale", saleId, "discount=${discount.minor}")
                }
                Outcome.Ok(CompletedSale(saleId, total, paid))
            }
        } catch (e: Rollback) {
            Outcome.Fail(e.reason)
        }
    }

    /** Collects (part of) what is owed on a sale. Same rules as paying a session: no overpaying, no repeats. */
    suspend fun paySale(
        saleId: Long,
        amount: Money,
        method: PaymentMethod,
        reference: String?,
        idempotencyKey: String,
    ): Outcome<Settlement> {
        if (!amount.isPositive || idempotencyKey.isBlank()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Settlement>> {
            val sale = sales.get(saleId) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (sale.status != SaleStatus.COMPLETED) return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            val settlement = Settlement(Money(sale.totalMinor), Money(payments.paidForSale(saleId)))

            if (payments.findByKey(idempotencyKey) != null) return@withTransaction Outcome.Ok(settlement)
            if (amount > settlement.remaining) return@withTransaction Outcome.Fail(FailReason.OVERPAYMENT)

            val rowId = payments.insertIgnore(
                Payment(
                    saleId = saleId,
                    amountMinor = amount.minor,
                    method = method,
                    paidAtWall = time.wallMillis(),
                    reference = reference?.trim()?.takeIf { it.isNotEmpty() },
                    idempotencyKey = idempotencyKey,
                ),
            )
            if (rowId == -1L) return@withTransaction Outcome.Ok(settlement)
            audit.log(AuditAction.PAYMENT_ADDED, "sale", saleId, "amount=${amount.minor}; method=$method")
            Outcome.Ok(settlement.withPayment(amount))
        }
    }

    /**
     * Cancels a stand-alone sale: puts the stock back and voids its payments (the money goes back
     * to the customer). The sale and the refund stay visible in the audit log.
     */
    suspend fun voidSale(saleId: Long): Outcome<Unit> = db.withTransaction<Outcome<Unit>> {
        val sale = sales.get(saleId) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        if (sale.status == SaleStatus.VOIDED) return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
        val now = time.wallMillis()
        val activePayments = payments.activeForSale(saleId)
        activePayments.forEach { payments.update(it.copy(voidedAtWall = now)) }
        sales.itemsOf(saleId).forEach { products.returnStock(it.productId, it.quantity) }
        sales.update(sale.copy(status = SaleStatus.VOIDED, voidedAtWall = now))
        audit.log(
            AuditAction.SALE_VOIDED,
            "sale",
            saleId,
            "total=${sale.totalMinor}; refunded=${activePayments.sumOf { it.amountMinor }}",
        )
        Outcome.Ok(Unit)
    }

    private suspend fun completedSale(saleId: Long): Outcome<CompletedSale> {
        val sale = sales.get(saleId) ?: return Outcome.Fail(FailReason.NOT_FOUND)
        return Outcome.Ok(CompletedSale(saleId, Money(sale.totalMinor), Money(payments.paidForSale(saleId))))
    }

    private companion object {
        const val MAX_QUANTITY = 999
    }
}
