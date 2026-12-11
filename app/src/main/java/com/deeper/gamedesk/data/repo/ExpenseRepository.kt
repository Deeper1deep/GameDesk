package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.allowed
import com.deeper.gamedesk.data.db.Expense
import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
import kotlinx.coroutines.flow.Flow

data class ExpenseDraft(
    val category: ExpenseCategory,
    val amountMinor: Long,
    val note: String?,
)

/** Shop expenses (rent, electricity...). Edits and cancellations are never silent: they are audited. */
class ExpenseRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val auth: AuthSessionProvider? = null,
    private val syncPolicy: SyncRoleProvider? = null,
) {
    private val dao = db.expenseDao()

    fun observeBetween(fromWall: Long, toWall: Long): Flow<List<Expense>> = dao.observeBetween(fromWall, toWall)

    fun observeTotalBetween(fromWall: Long, toWall: Long): Flow<Long> = dao.observeTotalBetween(fromWall, toWall)

    /**
     * Records an expense. [spentAtWall] backdates it (for example an expense from yesterday
     * entered today); it may not point into a day that is already closed, or into the future —
     * money that has not been spent yet cannot be recorded.
     */
    suspend fun add(draft: ExpenseDraft, spentAtWall: Long? = null): Outcome<Long> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.RECORD_EXPENSE)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (draft.amountMinor <= 0) return Outcome.Fail(FailReason.INVALID_INPUT)
        val spentAt = spentAtWall ?: time.wallMillis()
        if (spentAt > time.wallMillis()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Long>> {
            if (db.isClosedDay(businessDateOf(spentAt))) {
                return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)
            }
            val id = dao.insert(
                Expense(
                    category = draft.category,
                    amountMinor = draft.amountMinor,
                    note = draft.note?.trim()?.takeIf { it.isNotEmpty() },
                    spentAtWall = spentAt,
                ),
            )
            audit.log(AuditAction.EXPENSE_ADDED, "expense", id, "category=${draft.category}; amount=${draft.amountMinor}")
            Outcome.Ok(id)
        }
    }

    suspend fun update(id: Long, draft: ExpenseDraft): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.RECORD_EXPENSE)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (draft.amountMinor <= 0) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Unit>> {
            val old = dao.get(id) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (old.voidedAtWall != null) return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            if (db.isClosedDay(businessDateOf(old.spentAtWall))) {
                return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)
            }
            dao.update(
                old.copy(
                    category = draft.category,
                    amountMinor = draft.amountMinor,
                    note = draft.note?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
            audit.log(
                AuditAction.EXPENSE_EDITED,
                "expense",
                id,
                "amount ${old.amountMinor}->${draft.amountMinor}; category ${old.category}->${draft.category}",
            )
            Outcome.Ok(Unit)
        }
    }

    suspend fun void(id: Long): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.RECORD_EXPENSE)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        return db.withTransaction<Outcome<Unit>> {
        val old = dao.get(id) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        if (old.voidedAtWall != null) return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
        if (db.isClosedDay(businessDateOf(old.spentAtWall))) {
            return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)
        }
        dao.update(old.copy(voidedAtWall = time.wallMillis()))
        audit.log(AuditAction.EXPENSE_VOIDED, "expense", id, "category=${old.category}; amount=${old.amountMinor}")
            Outcome.Ok(Unit)
        }
    }
}
