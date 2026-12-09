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
     * stays as debt and can be paid later with another call. [amount] is what the customer
     * handed over; when it is more than the bill still needs, the excess is change the customer
     * takes back, so only the kept part is recorded (returned change never counts as collected
     * money and never pays down the bill beyond its total). With [tip] chosen, the excess is
     * kept instead: it is stored in [Payment.tipMinor] as extra revenue and the bill still
     * closes at exactly its total.
     * Sending the same [idempotencyKey] again (double tap, retry) returns the current state
     * without recording a second payment.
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
            // Only what the shop actually keeps is recorded: the bill-applied part is capped
            // at what is still owed, and the part above the bill is either returned change
            // (not recorded at all) or, with the tip choice, kept as a tip.
            val appliedMinor = minOf(amount.minor, settlement.remaining.minor)
            val tipMinor = if (tip) amount.minor - appliedMinor else 0L
            val keptMinor = appliedMinor + tipMinor
            val rowId = payments.insertIgnore(
                Payment(
                    sessionId = sessionId,
                    amountMinor = keptMinor,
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
                "amount=$keptMinor; handed=${amount.minor}; change=${amount.minor - keptMinor}; method=$method; tip=$tipMinor",
            )
            if (appliedMinor == 0L) return@withTransaction Outcome.Ok(settlement) // already fully paid
            Outcome.Ok(settlement.withPayment(Money(appliedMinor)))
        }
    }
}
