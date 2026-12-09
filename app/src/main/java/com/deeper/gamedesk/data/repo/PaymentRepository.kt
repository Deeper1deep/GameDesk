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
     * stays as debt and can be paid later with another call. Paying more than the total is
     * recorded too: the extra is change owed back to the customer ([Settlement.change]).
     * Sending the same [idempotencyKey] again (double tap, retry) returns the current state
     * without recording a second payment.
     * When the amount is more than the bill still needs, the excess is change owed back to the
     * customer; with [tip] chosen, the excess is kept as a tip instead: it is stored in
     * [Payment.tipMinor], does not pay down the bill, and the bill closes at exactly its total.
     */
    suspend fun paySession(
        sessionId: Long,
        amount: Money,
        method: PaymentMethod,
        reference: String?,
        idempotencyKey: String,
        tip: Boolean = false,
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
            // The tip is only the part above the bill; the bill itself closes at its total.
            val tipMinor = if (tip && amount > settlement.remaining) {
                (amount - settlement.remaining).minor
            } else {
                0L
            }
            val rowId = payments.insertIgnore(
                Payment(
                    sessionId = sessionId,
                    amountMinor = amount.minor,
                    tipMinor = tipMinor,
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
                "amount=${amount.minor}; method=$method; tip=$tipMinor",
            )
            Outcome.Ok(settlement.withPayment(amount - Money(tipMinor)))
        }
    }
}
