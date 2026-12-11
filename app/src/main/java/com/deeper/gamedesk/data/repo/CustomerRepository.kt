package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.Loyalty
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
import kotlinx.coroutines.flow.Flow

/** What the owner types in the add/edit customer form. */
data class CustomerDraft(
    val name: String,
    val phone: String?,
    val note: String?,
)

private fun CustomerDraft.isValid(): Boolean = name.isNotBlank()

/**
 * Customers and their loyalty points. A customer is never deleted: archiving hides
 * them from the list and the picker, and their history and points stay. Every write
 * here is audited in the same transaction as the change. Points earned by paying
 * are awarded by [PaymentRepository] and [SalesRepository] through the same
 * [CustomerDao] clamp — a balance never goes below zero, even when a void takes
 * points back after they were already spent.
 */
class CustomerRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val syncPolicy: SyncRoleProvider? = null,
) {
    private val dao = db.customerDao()

    fun observeActive(): Flow<List<Customer>> = dao.observeActive()

    /** Active customers whose name or phone contains [query]; empty query lists them all. */
    fun search(query: String): Flow<List<Customer>> = dao.search(query.trim())

    suspend fun get(id: Long): Customer? = dao.get(id)

    suspend fun add(draft: CustomerDraft): Outcome<Long> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!draft.isValid()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Long>> {
            val id = dao.insert(
                Customer(
                    name = draft.name.trim(),
                    phone = draft.phone?.trim()?.takeIf { it.isNotEmpty() },
                    note = draft.note?.trim()?.takeIf { it.isNotEmpty() },
                    createdAtWall = time.wallMillis(),
                ),
            )
            audit.log(AuditAction.CUSTOMER_ADDED, "customer", id, "name=${draft.name.trim()}")
            Outcome.Ok(id)
        }
    }

    suspend fun update(id: Long, draft: CustomerDraft): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!draft.isValid()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Unit>> {
            val old = dao.get(id)
            if (old == null || !old.active) return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            dao.update(
                old.copy(
                    name = draft.name.trim(),
                    phone = draft.phone?.trim()?.takeIf { it.isNotEmpty() },
                    note = draft.note?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
            audit.log(
                AuditAction.CUSTOMER_EDITED,
                "customer",
                id,
                "name ${old.name}->${draft.name.trim()}",
            )
            Outcome.Ok(Unit)
        }
    }

    /** Hides the customer. Sessions, sales and points recorded on them stay untouched. */
    suspend fun archive(id: Long): Outcome<Unit> = db.withTransaction<Outcome<Unit>> {
        val blocked = syncPolicy.mirrorBlock()
        if (blocked != null) return@withTransaction blocked
        val customer = dao.get(id)
        if (customer == null || !customer.active) return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        dao.update(customer.copy(active = false))
        audit.log(AuditAction.CUSTOMER_ARCHIVED, "customer", id, "name=${customer.name}")
        Outcome.Ok(Unit)
    }

    /**
     * Adds [points] to the balance (a manual award, e.g. a goodwill gesture).
     * Returns the new balance. [points] must be positive; use [spend] to take away.
     */
    suspend fun addPoints(id: Long, points: Int): Outcome<Int> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (points <= 0) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Int>> {
            if (dao.addPoints(id, points) != 1) return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            val balance = dao.get(id)?.points ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            audit.log(AuditAction.POINTS_ADDED, "customer", id, "points=+$points; balance=$balance")
            Outcome.Ok(balance)
        }
    }

    /**
     * Spends [points] from the balance. Returns the new balance. Spending more than
     * the balance holds spends only what is there — the balance lands at zero, never
     * below ([Loyalty.afterSpend]).
     */
    suspend fun spend(id: Long, points: Int): Outcome<Int> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (points <= 0) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Int>> {
            val before = dao.get(id)?.points ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            val spent = minOf(points, before.coerceAtLeast(0))
            if (dao.addPoints(id, -spent) != 1) return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            val balance = dao.get(id)?.points ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            audit.log(AuditAction.POINTS_SPENT, "customer", id, "points=-$spent; balance=$balance")
            Outcome.Ok(balance)
        }
    }
}
