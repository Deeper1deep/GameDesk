package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.allowed
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
import com.deeper.gamedesk.data.db.Product
import kotlinx.coroutines.flow.Flow

/**
 * What the owner types in the product form. When editing an existing product, [stockQty] is
 * ignored: stock only changes through sales and [ProductRepository.adjustStock], so every change
 * to the quantity has a reason.
 */
data class ProductDraft(
    val name: String,
    val category: String,
    val priceMinor: Long,
    val costMinor: Long?,
    val stockQty: Int,
    val lowStockThreshold: Int,
    val trackStock: Boolean,
)

private fun ProductDraft.isValid(): Boolean =
    name.isNotBlank() && priceMinor > 0 && (costMinor == null || costMinor >= 0) &&
        stockQty >= 0 && lowStockThreshold >= 0

class ProductRepository(
    private val db: GameDeskDatabase,
    private val audit: AuditLogger,
    private val auth: AuthSessionProvider? = null,
    private val syncPolicy: SyncRoleProvider? = null,
) {
    private val dao = db.productDao()

    fun observeAll(): Flow<List<Product>> = dao.observeAll()

    fun observeActive(): Flow<List<Product>> = dao.observeActive()

    fun observeLowStock(): Flow<List<Product>> = dao.observeLowStock()

    suspend fun add(draft: ProductDraft): Outcome<Long> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.MANAGE_PRODUCTS)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (!draft.isValid()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Long>> {
            if (dao.countActiveWithName(draft.name.trim(), 0L) > 0) {
                return@withTransaction Outcome.Fail(FailReason.DUPLICATE_NAME)
            }
            val id = dao.insert(
                Product(
                    name = draft.name.trim(),
                    category = draft.category.trim(),
                    priceMinor = draft.priceMinor,
                    costMinor = draft.costMinor,
                    stockQty = draft.stockQty,
                    lowStockThreshold = draft.lowStockThreshold,
                    trackStock = draft.trackStock,
                ),
            )
            audit.log(
                AuditAction.PRODUCT_ADDED, "product", id,
                "price=${draft.priceMinor}; stock=${draft.stockQty}; name=${draft.name.trim()}; " +
                    "category=${draft.category.trim()}; cost=${draft.costMinor}; " +
                    "lowStock=${draft.lowStockThreshold}; track=${draft.trackStock}",
            )
            Outcome.Ok(id)
        }
    }

    /** Edits name, category, prices, alert level and stock tracking. Never touches old sales. */
    suspend fun update(id: Long, draft: ProductDraft): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.MANAGE_PRODUCTS)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (!draft.isValid()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Unit>> {
            val old = dao.get(id) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (dao.countActiveWithName(draft.name.trim(), id) > 0) {
                return@withTransaction Outcome.Fail(FailReason.DUPLICATE_NAME)
            }
            dao.update(
                old.copy(
                    name = draft.name.trim(),
                    category = draft.category.trim(),
                    priceMinor = draft.priceMinor,
                    costMinor = draft.costMinor,
                    lowStockThreshold = draft.lowStockThreshold,
                    trackStock = draft.trackStock,
                ),
            )
            // Every changed field, old->new, in one entry; the actor and time come from the logger.
            val changes = buildList {
                if (old.name != draft.name.trim()) add("name '${old.name}'->'${draft.name.trim()}'")
                if (old.category != draft.category.trim()) add("category '${old.category}'->'${draft.category.trim()}'")
                if (old.lowStockThreshold != draft.lowStockThreshold) {
                    add("lowStock ${old.lowStockThreshold}->${draft.lowStockThreshold}")
                }
                if (old.trackStock != draft.trackStock) add("track ${old.trackStock}->${draft.trackStock}")
            }
            if (changes.isNotEmpty()) {
                audit.log(AuditAction.PRODUCT_EDITED, "product", id, changes.joinToString("; "))
            }
            if (old.priceMinor != draft.priceMinor || old.costMinor != draft.costMinor) {
                audit.log(
                    AuditAction.PRODUCT_PRICE_CHANGED,
                    "product",
                    id,
                    "price ${old.priceMinor}->${draft.priceMinor}; cost ${old.costMinor}->${draft.costMinor}",
                )
            }
            Outcome.Ok(Unit)
        }
    }

    /** Hides (or restores) a product. Its history stays; it is never deleted. */
    suspend fun setActive(id: Long, active: Boolean): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.MANAGE_PRODUCTS)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        return db.withTransaction<Outcome<Unit>> {
            val product = dao.get(id) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (product.active != active) {
                dao.update(product.copy(active = active))
                audit.log(
                    if (active) AuditAction.PRODUCT_RESTORED else AuditAction.PRODUCT_ARCHIVED,
                    "product",
                    id,
                    "name=${product.name}; active ${product.active}->$active",
                )
            }
            Outcome.Ok(Unit)
        }
    }

    /**
     * Adds ([delta] > 0, a purchase) or removes ([delta] < 0, loss or count correction) stock.
     * The quantity can never go below zero. Returns the new quantity.
     */
    suspend fun adjustStock(id: Long, delta: Int, note: String? = null): Outcome<Int> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.MANAGE_PRODUCTS)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        return db.withTransaction<Outcome<Int>> {
            val product = dao.get(id) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (!product.trackStock || delta == 0) return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            val newQty = product.stockQty + delta
            if (newQty < 0) return@withTransaction Outcome.Fail(FailReason.INSUFFICIENT_STOCK)
            dao.update(product.copy(stockQty = newQty))
            audit.log(
                AuditAction.STOCK_ADJUSTED,
                "product",
                id,
                "delta=$delta; ${product.stockQty}->$newQty" + (note?.let { "; note=$it" } ?: ""),
            )
            Outcome.Ok(newQty)
        }
    }
}
