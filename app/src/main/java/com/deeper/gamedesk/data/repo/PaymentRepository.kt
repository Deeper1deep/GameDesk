package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.Settlement
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.Payment
import com.deeper.gamedesk.data.db.PaymentMethod
import kotlinx.coroutines.flow.Flow

class PaymentRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
) {
    private val payments = db.paymentDao()
    private val sessions = db.sessionDao()

    /** Money collected (by payment date, not sale date) in [fromWall, toWall). */
    fun observeCollectedBetween(fromWall: Long, toWall: Long): Flow<Long> =
        payments.observeCollectedBetween(fromWall, toWall)

    suspend fun settlementOfSession(sessionId: Long): Outcome<Settlement> =
        db.withTransaction<Outcome<Settlement>> {
            val session = sessions.get(sessionId)
                ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            val total = session.totalMinor
                ?: return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            Outcome.Ok(Settlement(Money(total), Money(payments.paidForSession(sessionId))))
        }


    /**
     * Records one payment against a finished session. A payment may be partial; any amount left
     * stays as debt and can be paid later with another call. Sending the same [idempotencyKey]
     * again (double tap, retry) returns the current state without recording a second payment.
     */
    suspend fun paySession(
        sessionId: Long,
        amount: Money,
        method: PaymentMethod,
        reference: String?,
        idempotencyKey: String,
    ): Outcome<Settlement> {
        if (!amount.isPositive || idempotencyKey.isBlank()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Settlement>> {
            val session = sessions.get(sessionId)
                ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            val total = session.totalMinor
                ?: return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            val paidBefore = Money(payments.paidForSession(sessionId))
            val settlement = Settlement(Money(total), paidBefore)

            if (payments.findByKey(idempotencyKey) != null) {
                return@withTransaction Outcome.Ok(settlement) // already recorded
            }
            if (amount > settlement.remaining) {
                return@withTransaction Outcome.Fail(FailReason.OVERPAYMENT)
            }
            val rowId = payments.insertIgnore(
                Payment(
                    sessionId = sessionId,
                    amountMinor = amount.minor,
                    method = method,

                    paidAtWall = time.wallMillis(),
                    reference = reference?.trim()?.takeIf { it.isNotEmpty() },
                    idempotencyKey = idempotencyKey,
                ),
            )
            if (rowId == -1L) return@withTransaction Outcome.Ok(settlement)
            audit.log(
                AuditAction.PAYMENT_ADDED,
                "session",
                sessionId,
                "amount=${amount.minor}; method=$method",
            )
            Outcome.Ok(settlement.withPayment(amount))
        }
    }
}
