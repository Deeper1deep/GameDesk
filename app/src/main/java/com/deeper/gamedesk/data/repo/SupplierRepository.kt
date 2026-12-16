package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.allowed
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.data.db.SupplierPayment
import com.deeper.gamedesk.data.db.SupplierPurchase
import com.deeper.gamedesk.data.db.SupplierPurchaseItem
import com.deeper.gamedesk.data.db.SupplierRow
import com.deeper.gamedesk.data.db.SupplierTotals
import kotlinx.coroutines.flow.Flow

/** What the owner types in the add/edit supplier form. */
data class SupplierDraft(
    val name: String,
    val phone: String?,
    val address: String?,
    val notes: String?,
)

private fun SupplierDraft.isValid(): Boolean = name.isNotBlank()

/** One line of a purchase, as the owner entered it. The total is computed, never typed in. */
data class PurchaseLineInput(
    val productId: Long,
    val quantity: Int,
    val unitCostMinor: Long,
)

data class PurchaseDraft(
    val supplierId: Long,
    val items: List<PurchaseLineInput>,
    /** Paid at creation, 0..total. */
    val paidMinor: Long,
    /**
     * The method the initial payment is recorded with. Required when [paidMinor] > 0:
     * a [SupplierPayment] always carries a payment method, and the purchase itself
     * has no method field to fall back on.
     */
    val paidMethod: PaymentMethod?,
    val notes: String?,
)

data class PurchaseWithItems(
    val purchase: SupplierPurchase,
    val items: List<SupplierPurchaseItem>,
)

data class SupplierPaymentDraft(
    val supplierId: Long,
    /** The purchase this payment is against, or null for a general payment. */
    val purchaseId: Long?,
    val amountMinor: Long,
    val method: PaymentMethod,
    val notes: String?,
)

/** A supplier with both sides of its balance; [balance] is purchases minus payments. */
data class SupplierDetails(
    val supplier: Supplier,
    val totalPurchases: Long,
    val totalPayments: Long,
) {
    val balance: Long get() = totalPurchases - totalPayments
}

/**
 * Suppliers and their purchases and payments. A supplier with any purchase or
 * payment history is never physically deleted: archiving hides them from the
 * list, and their history stays. Every write here is audited in the same
 * transaction as the change.
 *
 * Money is integer piastres throughout ([Money]); the two-decimal entry
 * parsing lives in [com.deeper.gamedesk.billing.CurrencyUtils] and the UI,
 * never here.
 */
class SupplierRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val syncPolicy: SyncRoleProvider? = null,
    private val auth: AuthSessionProvider? = null,
) {
    private val suppliers = db.supplierDao()
    private val purchases = db.supplierPurchaseDao()
    private val payments = db.supplierPaymentDao()
    private val products = db.productDao()

    /** Thrown inside a transaction to undo everything already written by it. */
    private class Rollback(val reason: FailReason) : RuntimeException()

    fun observeActive(): Flow<List<Supplier>> = suppliers.observeActive()

    fun observeArchived(): Flow<List<Supplier>> = suppliers.observeArchived()

    /** Suppliers whose name or phone contains [query], in one archive state; empty query lists them all. */
    fun search(query: String, archived: Boolean): Flow<List<Supplier>> =
        suppliers.search(query.trim(), archived)

    /** The same search with each supplier's outstanding balance attached. */
    fun searchWithBalance(query: String, archived: Boolean): Flow<List<SupplierRow>> =
        suppliers.searchWithBalance(query.trim(), archived)

    fun observeById(id: Long): Flow<Supplier?> = suppliers.observeById(id)

    suspend fun get(id: Long): Supplier? = suppliers.get(id)

    /** Both sides of one supplier's balance, observed, for the details screen. */
    fun observeTotals(supplierId: Long): Flow<SupplierTotals> = suppliers.observeTotals(supplierId)

    /** The supplier's outstanding balance: total purchases minus total payments. Never negative. */
    suspend fun balance(supplierId: Long): Long {
        val totals = suppliers.totals(supplierId)
        return (totals.totalPurchases - totals.totalPayments).coerceAtLeast(0L)
    }

    suspend fun details(supplierId: Long): SupplierDetails? {
        val supplier = suppliers.get(supplierId) ?: return null
        val totals = suppliers.totals(supplierId)
        return SupplierDetails(supplier, totals.totalPurchases, totals.totalPayments)
    }

    fun observePurchases(supplierId: Long): Flow<List<SupplierPurchase>> =
        purchases.observeForSupplier(supplierId)

    fun observePayments(supplierId: Long): Flow<List<SupplierPayment>> =
        payments.observeForSupplier(supplierId)

    /** Item count per purchase, for the details screen's history rows. */
    fun itemCounts(): Flow<Map<Long, Int>> = purchases.itemCounts()

    suspend fun purchaseWithItems(purchaseId: Long): PurchaseWithItems? {
        val purchase = purchases.get(purchaseId) ?: return null
        return PurchaseWithItems(purchase, purchases.itemsOf(purchaseId))
    }

    /**
     * What is still owed on one purchase: total minus [SupplierPurchase.paidAmount].
     * [SupplierPurchase.paidAmount] is the running total paid against the purchase —
     * the initial payment plus every later purchase-linked payment — so the linked
     * payments must NOT be subtracted again: the initial payment is recorded both
     * as [SupplierPurchase.paidAmount] and as a [SupplierPayment] row, and
     * subtracting both would double-count it. Null when the purchase does not exist.
     */
    suspend fun purchaseRemaining(purchaseId: Long): Long? {
        val purchase = purchases.get(purchaseId) ?: return null
        return (purchase.totalAmount - purchase.paidAmount).coerceAtLeast(0L)
    }

    suspend fun add(draft: SupplierDraft): Outcome<Long> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.MANAGE_SUPPLIERS)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (!draft.isValid()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Long>> {
            val now = time.wallMillis()
            val id = suppliers.insert(
                Supplier(
                    name = draft.name.trim(),
                    phone = draft.phone?.trim()?.takeIf { it.isNotEmpty() },
                    address = draft.address?.trim()?.takeIf { it.isNotEmpty() },
                    notes = draft.notes?.trim()?.takeIf { it.isNotEmpty() },
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            audit.log(AuditAction.SUPPLIER_ADDED, "supplier", id, "name=${draft.name.trim()}")
            Outcome.Ok(id)
        }
    }

    suspend fun update(id: Long, draft: SupplierDraft): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.MANAGE_SUPPLIERS)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (!draft.isValid()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Unit>> {
            val old = suppliers.get(id)
            if (old == null || old.isArchived) return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            suppliers.update(
                old.copy(
                    name = draft.name.trim(),
                    phone = draft.phone?.trim()?.takeIf { it.isNotEmpty() },
                    address = draft.address?.trim()?.takeIf { it.isNotEmpty() },
                    notes = draft.notes?.trim()?.takeIf { it.isNotEmpty() },
                    updatedAt = time.wallMillis(),
                ),
            )
            audit.log(
                AuditAction.SUPPLIER_EDITED,
                "supplier",
                id,
                "name ${old.name}->${draft.name.trim()}",
            )
            Outcome.Ok(Unit)
        }
    }

    /** Hides the supplier. Purchases, items and payments recorded on them stay untouched. */
    suspend fun archive(id: Long): Outcome<Unit> = db.withTransaction<Outcome<Unit>> {
        val blocked = syncPolicy.mirrorBlock()
        if (blocked != null) return@withTransaction blocked
        if (!auth.allowed(AppPermission.MANAGE_SUPPLIERS)) return@withTransaction Outcome.Fail(FailReason.UNAUTHORIZED)
        val supplier = suppliers.get(id)
        if (supplier == null || supplier.isArchived) return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        suppliers.update(supplier.copy(isArchived = true, updatedAt = time.wallMillis()))
        audit.log(AuditAction.SUPPLIER_ARCHIVED, "supplier", id, "name=${supplier.name}")
        Outcome.Ok(Unit)
    }

    /**
     * Physically deletes a supplier — only when it has no purchase or payment
     * history at all. Anything with history is refused ([FailReason.INVALID_STATE]):
     * archive it instead. The app has no other physical delete; this one exists
     * so a supplier added by mistake can be removed before it is ever used.
     */
    suspend fun delete(id: Long): Outcome<Unit> = db.withTransaction<Outcome<Unit>> {
        val blocked = syncPolicy.mirrorBlock()
        if (blocked != null) return@withTransaction blocked
        if (!auth.allowed(AppPermission.MANAGE_SUPPLIERS)) return@withTransaction Outcome.Fail(FailReason.UNAUTHORIZED)
        val supplier = suppliers.get(id) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        if (purchases.countForSupplier(id) > 0 || payments.countForSupplier(id) > 0) {
            return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
        }
        suppliers.delete(id)
        audit.log(AuditAction.SUPPLIER_DELETED, "supplier", id, "name=${supplier.name}")
        Outcome.Ok(Unit)
    }

    // ---- purchases --------------------------------------------------------------------

    /**
     * Records a purchase and its stock in ONE transaction: the purchase row, every
     * item row, the stock increase on every tracked product, the initial payment
     * when [PurchaseDraft.paidMinor] > 0, and the audit event — or nothing at all.
     *
     * The total is the sum of the line totals, computed here, never typed in. A
     * purchase only adds to stock: it never replaces it, so a count correction is
     * recorded by entering the additional units actually received.
     */
    suspend fun createPurchase(draft: PurchaseDraft): Outcome<Long> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.SUPPLIER_TRANSACTIONS)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (draft.items.isEmpty() || draft.paidMinor < 0) return Outcome.Fail(FailReason.INVALID_INPUT)
        if (draft.items.any { it.quantity !in 1..MAX_QUANTITY || it.unitCostMinor < 0 }) {
            return Outcome.Fail(FailReason.INVALID_INPUT)
        }
        if (draft.paidMinor > 0 && draft.paidMethod == null) return Outcome.Fail(FailReason.INVALID_INPUT)
        return try {
            db.withTransaction<Outcome<Long>> {
                val supplier = suppliers.get(draft.supplierId)
                if (supplier == null || supplier.isArchived) {
                    return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
                }

                // First look at everything (no writes), so most mistakes fail before any change.
                val resolved = ArrayList<ResolvedLine>()
                var total = Money.ZERO
                for (line in draft.items) {
                    val product = products.get(line.productId)
                    if (product == null || !product.active) {
                        return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
                    }
                    val lineTotal = try {
                        Money(line.unitCostMinor) * line.quantity
                    } catch (e: ArithmeticException) {
                        return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
                    }
                    resolved += ResolvedLine(product, line.quantity, line.unitCostMinor, lineTotal.minor)
                    total = try {
                        total + lineTotal
                    } catch (e: ArithmeticException) {
                        return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
                    }
                }
                if (total <= Money.ZERO) return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
                if (draft.paidMinor > total.minor) return@withTransaction Outcome.Fail(FailReason.OVERPAYMENT)
                val paidMethod = if (draft.paidMinor > 0) {
                    draft.paidMethod ?: return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
                } else {
                    null
                }

                val now = time.wallMillis()
                val purchaseId = purchases.insert(
                    SupplierPurchase(
                        supplierId = draft.supplierId,
                        totalAmount = total.minor,
                        paidAmount = draft.paidMinor,
                        purchaseDate = now,
                        notes = draft.notes?.trim()?.takeIf { it.isNotEmpty() },
                        createdAt = now,
                    ),
                )
                purchases.insertItems(
                    resolved.map { line ->
                        SupplierPurchaseItem(
                            purchaseId = purchaseId,
                            productId = line.product.id,
                            productName = line.product.name,
                            quantity = line.quantity,
                            unitCost = line.unitCostMinor,
                            lineTotal = line.lineTotalMinor,
                        )
                    },
                )
                // Stock only grows, and only for products that track it — the same rule
                // sales use when taking stock. A product that does not track stock
                // keeps its quantity; the purchase lines still record what arrived.
                for (line in resolved) {
                    if (line.product.trackStock && products.addStock(line.product.id, line.quantity) != 1) {
                        throw Rollback(FailReason.INVALID_STATE)
                    }
                }
                if (draft.paidMinor > 0 && paidMethod != null) {
                    payments.insert(
                        SupplierPayment(
                            supplierId = draft.supplierId,
                            purchaseId = purchaseId,
                            amount = draft.paidMinor,
                            paymentMethod = paidMethod.name,
                            paymentDate = now,
                            notes = null,
                            createdAt = now,
                        ),
                    )
                }
                audit.log(
                    AuditAction.SUPPLIER_PURCHASE_RECORDED,
                    "supplier_purchase",
                    purchaseId,
                    "supplierId=${draft.supplierId}; total=${total.minor}; paid=${draft.paidMinor}; items=${resolved.size}",
                )
                Outcome.Ok(purchaseId)
            }
        } catch (e: Rollback) {
            Outcome.Fail(e.reason)
        }
    }

    // ---- payments ---------------------------------------------------------------------

    /**
     * Records a payment to a supplier. A purchase-linked payment ([SupplierPaymentDraft.purchaseId]
     * set) must stay within that purchase's remaining balance and the purchase must
     * belong to this supplier; a general payment must stay within the supplier's
     * overall outstanding balance. Either way the balance can never go negative.
     * Paying an archived supplier's outstanding debt is allowed — archiving hides
     * the supplier, it does not forgive what is owed.
     */
    suspend fun recordPayment(draft: SupplierPaymentDraft): Outcome<Long> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.SUPPLIER_TRANSACTIONS)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (draft.amountMinor <= 0) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Long>> {
            val supplier = suppliers.get(draft.supplierId)
                ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (draft.purchaseId != null) {
                val purchase = purchases.get(draft.purchaseId)
                    ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
                if (purchase.supplierId != draft.supplierId) {
                    return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
                }
                // paidAmount already includes the initial payment and every earlier
                // linked payment, so the remaining balance is total minus paidAmount.
                val remaining = purchase.totalAmount - purchase.paidAmount
                if (draft.amountMinor > remaining) {
                    return@withTransaction Outcome.Fail(FailReason.OVERPAYMENT)
                }
            } else {
                val totals = suppliers.totals(draft.supplierId)
                val balance = totals.totalPurchases - totals.totalPayments
                if (draft.amountMinor > balance) {
                    return@withTransaction Outcome.Fail(FailReason.OVERPAYMENT)
                }
            }
            val now = time.wallMillis()
            val id = payments.insert(
                SupplierPayment(
                    supplierId = draft.supplierId,
                    purchaseId = draft.purchaseId,
                    amount = draft.amountMinor,
                    paymentMethod = draft.method.name,
                    paymentDate = now,
                    notes = draft.notes?.trim()?.takeIf { it.isNotEmpty() },
                    createdAt = now,
                ),
            )
            // Keep the purchase's paid amount in step: it is the running total paid
            // against the purchase, and purchaseRemaining() reads it directly.
            if (draft.purchaseId != null) {
                val purchase = purchases.get(draft.purchaseId)
                if (purchase != null) {
                    purchases.update(purchase.copy(paidAmount = purchase.paidAmount + draft.amountMinor))
                }
            }
            audit.log(
                AuditAction.SUPPLIER_PAYMENT_RECORDED,
                "supplier_payment",
                id,
                "supplierId=${draft.supplierId}; purchaseId=${draft.purchaseId}; amount=${draft.amountMinor}; method=${draft.method}",
            )
            Outcome.Ok(id)
        }
    }

    private companion object {
        const val MAX_QUANTITY = 999
    }

    /** One validated purchase line, with the product row it was resolved against. */
    private data class ResolvedLine(
        val product: Product,
        val quantity: Int,
        val unitCostMinor: Long,
        val lineTotalMinor: Long,
    )
}
