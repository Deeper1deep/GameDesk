package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.Loyalty
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.billing.Settlement
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.allowed
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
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
 * line at the moment of sale, as is how much stock the line took ([SessionItem.stockTakenQty] /
 * [SaleItem.stockTakenQty]) so a void always returns exactly that.
 */
class SalesRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val auth: AuthSessionProvider? = null,
    private val syncPolicy: SyncRoleProvider? = null,
) {
    private val products = db.productDao()
    private val items = db.sessionItemDao()
    private val sales = db.saleDao()
    private val payments = db.paymentDao()
    private val sessions = db.sessionDao()
    private val customers = db.customerDao()

    /** Thrown inside a transaction to undo everything already written by it. */
    private class Rollback(val reason: FailReason) : RuntimeException()

    fun observeSessionItems(sessionId: Long): Flow<List<SessionItem>> = items.observeFor(sessionId)

    /** One stand-alone sale, for the receipt. */
    suspend fun get(id: Long): Sale? = sales.get(id)

    /** The lines of one stand-alone sale, for the receipt. */
    suspend fun itemsOf(saleId: Long): List<SaleItem> = sales.itemsOf(saleId)

    /** Product totals of every open session, to show the running bill on each station card. */
    fun observeOpenItemTotals(): Flow<List<SessionItemsTotal>> = items.observeOpenTotals()

    fun observeSalesBetween(fromWall: Long, toWall: Long): Flow<List<Sale>> =
        sales.observeBetween(fromWall, toWall)

    fun observeSalesRevenueBetween(fromWall: Long, toWall: Long): Flow<Long> =
        sales.observeRevenueBetween(fromWall, toWall)

    // ---- products on a session -----------------------------------------------------------

    /** Adds [quantity] of a product to a running or paused session. The bill picks it up on finish. */
    suspend fun addToSession(sessionId: Long, productId: Long, quantity: Int): Outcome<Long> {
        syncPolicy.mirrorBlock()?.let { return it }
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
                    stockTakenQty = if (product.trackStock) quantity else 0,
                ),
            )
            Outcome.Ok(id)
        }
    }

    /**
     * Cancels a product line of a session that is still open and puts the stock back.
     * After the session is finished its bill is fixed and this is refused. The stock taken
     * at sale time is what comes back ([SessionItem.stockTakenQty]) — even if the product
     * no longer tracks stock, the units taken then are still owed back.
     */
    suspend fun voidSessionItem(itemId: Long): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.VOID_SALE)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        return db.withTransaction<Outcome<Unit>> {
        val item = items.get(itemId) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        if (item.voidedAtWall != null) return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
        val session = sessions.get(item.sessionId)
            ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        if (session.status == SessionStatus.COMPLETED) {
            return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
        }
        items.update(item.copy(voidedAtWall = time.wallMillis()))
        restock(item.productId, item.stockTakenQty, "session_item", itemId)
        audit.log(
            AuditAction.SESSION_ITEM_VOIDED,
            "session_item",
            itemId,
            "product=${item.productName}; quantity=${item.quantity}; amount=${item.unitPriceMinor * item.quantity}",
        )
            Outcome.Ok(Unit)
        }
    }

    /**
     * Puts the stock of one voided line back: exactly what the line took at sale time
     * ([SessionItem.stockTakenQty] / [SaleItem.stockTakenQty]). The product's *current*
     * trackStock flag is deliberately not consulted — a product that stopped tracking stock
     * after the sale still owes the units back. A line that took nothing (trackStock was
     * off at sale time) restocks nothing. The void itself always stands; a restock that
     * affects 0 rows (the product row is gone) is surfaced in the audit log.
     */
    private suspend fun restock(productId: Long, stockTakenQty: Int, entityType: String, entityId: Long) {
        if (stockTakenQty <= 0) return
        if (products.returnStockTaken(productId, stockTakenQty) != 1) {
            audit.log(
                AuditAction.STOCK_RESTORE_SKIPPED,
                entityType,
                entityId,
                "productId=$productId; quantity=$stockTakenQty; product is gone, stock not restored",
            )
        }
    }

    // ---- stand-alone sales ---------------------------------------------------------------

    /**
     * Sells products without a play session. All lines are sold or none are: if one runs short of
     * stock, nothing is taken and nothing is recorded. With a [payment] the sale is collected
     * (fully or partly); without one the whole amount stays as debt.
     *
     * [idempotencyKey] is the key of the sale itself, checked first regardless of [payment]:
     * replaying a sale with the same key returns the existing sale instead of creating a
     * second one, and a key that belongs to a voided sale is rejected. When no explicit key
     * is given, the payment's key is used (a sale without a payment and without a key cannot
     * be deduplicated). The key is stored on the sale row (v6).
     * [customerId] links the sale to a customer record (their payment earns loyalty
     * points); null means a walk-in with no record. An unknown or archived customer
     * is refused.
     */
    suspend fun sell(
        lines: List<SaleLine>,
        customerName: String?,
        discount: Money = Money.ZERO,
        payment: SalePaymentInput? = null,
        idempotencyKey: String? = null,
        customerId: Long? = null,
    ): Outcome<CompletedSale> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (lines.isEmpty() || lines.any { it.quantity !in 1..MAX_QUANTITY } || discount.isNegative) {
            return Outcome.Fail(FailReason.INVALID_INPUT)
        }
        if (discount.isPositive && !auth.allowed(AppPermission.APPLY_DISCOUNT)) {
            return Outcome.Fail(FailReason.UNAUTHORIZED)
        }
        if (payment != null && (!payment.amount.isPositive || payment.idempotencyKey.isBlank())) {
            return Outcome.Fail(FailReason.INVALID_INPUT)
        }
        if (idempotencyKey != null && idempotencyKey.isBlank()) {
            return Outcome.Fail(FailReason.INVALID_INPUT)
        }
        val wanted = lines.groupBy { it.productId }.map { (productId, group) -> productId to group.sumOf { it.quantity } }

        return try {
            db.withTransaction<Outcome<CompletedSale>> {
                // The sale's own key, checked before anything else: a replay is answered even
                // on a closed day, and a key of a voided sale is rejected, not replayed.
                val saleKey = idempotencyKey ?: payment?.idempotencyKey
                if (saleKey != null) {
                    val existingSale = sales.findByKey(saleKey)
                    if (existingSale != null) {
                        if (existingSale.status == SaleStatus.VOIDED) {
                            return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
                        }
                        return@withTransaction completedSale(existingSale.id)
                    }
                }
                // A replay is answered even on a closed day; only a NEW sale is refused there.
                if (db.isClosedDay(businessDateOf(time.wallMillis()))) {
                    return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)
                }
                if (customerId != null) {
                    val customer = customers.get(customerId)
                    if (customer == null || !customer.active) {
                        return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
                    }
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
                        customerId = customerId,
                        discountMinor = discount.minor,
                        totalMinor = total.minor,
                        idempotencyKey = saleKey,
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
                            stockTakenQty = if (product.trackStock) quantity else 0,
                        )
                    },
                )
                var paid = Money.ZERO
                if (payment != null) {
                    val paymentRowId = payments.insertIgnore(
                        Payment(
                            saleId = saleId,
                            amountMinor = payment.amount.minor,
                            method = payment.method,
                            paidAtWall = time.wallMillis(),
                            reference = payment.reference?.trim()?.takeIf { it.isNotEmpty() },
                            idempotencyKey = payment.idempotencyKey,
                        ),
                    )
                    // The key was taken after the check above: roll the whole sale back
                    // instead of reporting it as paid with no payment row.
                    if (paymentRowId == -1L) throw Rollback(FailReason.INVALID_INPUT)
                    paid = payment.amount
                    // Loyalty: the sale's customer earns one point per whole pound paid.
                    // A sale payment has no tip, so the whole amount is bill-applied.
                    val earned = if (customerId != null) Loyalty.earned(payment.amount.minor) else 0
                    if (earned > 0) customerId?.let { customers.addPoints(it, earned) }
                    audit.log(AuditAction.PAYMENT_ADDED, "sale", saleId, "amount=${payment.amount.minor}; method=${payment.method}; points=$earned")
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
        syncPolicy.mirrorBlock()?.let { return it }
        if (!amount.isPositive || idempotencyKey.isBlank()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Settlement>> {
            val sale = sales.get(saleId) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (sale.status != SaleStatus.COMPLETED) return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            val settlement = Settlement(Money(sale.totalMinor), Money(payments.paidForSale(saleId)))

            val existing = payments.findByKey(idempotencyKey)
            if (existing != null) {
                if (existing.saleId == saleId && existing.voidedAtWall == null) {
                    return@withTransaction Outcome.Ok(settlement) // already recorded
                }
                return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
            }
            // A replay is answered even on a closed day; only a NEW payment is refused there.
            if (db.isClosedDay(businessDateOf(time.wallMillis()))) {
                return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)
            }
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
            if (rowId == -1L) return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
            // Loyalty: the sale's customer earns one point per whole pound paid.
            val earned = if (sale.customerId != null) Loyalty.earned(amount.minor) else 0
            if (earned > 0) sale.customerId?.let { customers.addPoints(it, earned) }
            audit.log(AuditAction.PAYMENT_ADDED, "sale", saleId, "amount=${amount.minor}; method=$method; points=$earned")
            Outcome.Ok(settlement.withPayment(amount))
        }
    }

    /**
     * Cancels a stand-alone sale: puts the stock back and voids its payments (the money goes back
     * to the customer). The sale and the refund stay visible in the audit log. A sale from a day
     * that is already closed cannot be voided — its revenue and payments belong to that closing —
     * reopen the day first. Each line returns exactly the stock it took at sale time
     * ([SaleItem.stockTakenQty]), even if its product no longer tracks stock.
     */
    suspend fun voidSale(saleId: Long): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.VOID_SALE)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        return db.withTransaction<Outcome<Unit>> {
        val sale = sales.get(saleId) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        if (sale.status == SaleStatus.VOIDED) return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
        if (db.isClosedDay(businessDateOf(sale.createdAtWall))) {
            return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)
        }
        val now = time.wallMillis()
        val activePayments = payments.activeForSale(saleId)
        if (activePayments.any { db.isClosedDay(businessDateOf(it.paidAtWall)) }) {
            return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)
        }
        activePayments.forEach { payments.update(it.copy(voidedAtWall = now)) }
        sales.itemsOf(saleId).forEach { restock(it.productId, it.stockTakenQty, "sale", saleId) }
        sales.update(sale.copy(status = SaleStatus.VOIDED, voidedAtWall = now))
        // Loyalty: the points the sale's payments earned come back, clamped at zero
        // when they were already spent.
        val revoked = activePayments.sumOf { Loyalty.earned(it.amountMinor - it.tipMinor) }
        if (revoked > 0) sale.customerId?.let { customers.addPoints(it, -revoked) }
        audit.log(
            AuditAction.SALE_VOIDED,
            "sale",
            saleId,
            "total=${sale.totalMinor}; refunded=${activePayments.sumOf { it.amountMinor }}; pointsRevoked=$revoked",
        )
            Outcome.Ok(Unit)
        }
    }

    private suspend fun completedSale(saleId: Long): Outcome<CompletedSale> {
        val sale = sales.get(saleId) ?: return Outcome.Fail(FailReason.NOT_FOUND)
        return Outcome.Ok(CompletedSale(saleId, Money(sale.totalMinor), Money(payments.paidForSale(saleId))))
    }

    private companion object {
        const val MAX_QUANTITY = 999
    }
}
