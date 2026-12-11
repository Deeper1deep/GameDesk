package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.Loyalty
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.Settlement
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
import com.deeper.gamedesk.data.db.Payment
import com.deeper.gamedesk.data.db.PaymentMethod
import kotlinx.coroutines.flow.Flow

class PaymentRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val syncPolicy: SyncRoleProvider? = null,
) {
    private val payments = db.paymentDao()
    private val sessions = db.sessionDao()
    private val customers = db.customerDao()

    /** Money collected (by payment date, not sale date) in [fromWall, toWall). */
    fun observeCollectedBetween(fromWall: Long, toWall: Long): Flow<Long> =
        payments.observeCollectedBetween(fromWall, toWall)

    /** Non-voided payments of one session, for the receipt: latest one names the method. */
    suspend fun paymentsForSession(sessionId: Long): List<Payment> =
        payments.activeForSession(sessionId)

    /** Non-voided payments of one sale, for the receipt. */
    suspend fun paymentsForSale(saleId: Long): List<Payment> =
        payments.activeForSale(saleId)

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
     * without recording a second payment. A key that belongs to a different payment (another
     * session, a sale) is refused: keys are scoped to the payment they created.
     * A payment that keeps nothing — the bill is already fully paid and no tip was chosen —
     * records nothing: no zero-amount row, no consumed key, no audit event.
     */
    suspend fun paySession(
        sessionId: Long,
        amount: Money,
        method: PaymentMethod,
        reference: String?,
        idempotencyKey: String,
        tip: Boolean = false,
    ): Outcome<Settlement> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!amount.isPositive || idempotencyKey.isBlank()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Settlement>> {
            val session = sessions.get(sessionId)
                ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            val total = session.totalMinor
                ?: return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            val paidBefore = Money(payments.paidForSession(sessionId))
            val settlement = Settlement(Money(total), paidBefore)

            val existing = payments.findByKey(idempotencyKey)
            if (existing != null) {
                if (existing.sessionId == sessionId && existing.voidedAtWall == null) {
                    return@withTransaction Outcome.Ok(settlement) // already recorded
                }
                return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
            }
            // A replay is answered even on a closed day; only a NEW payment is refused there.
            if (db.isClosedDay(businessDateOf(time.wallMillis()))) {
                return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)
            }
            // Only what the shop actually keeps is recorded: the bill-applied part is capped
            // at what is still owed, and the part above the bill is either returned change
            // (not recorded at all) or, with the tip choice, kept as a tip.
            val appliedMinor = minOf(amount.minor, settlement.remaining.minor)
            val tipMinor = if (tip) amount.minor - appliedMinor else 0L
            val keptMinor = appliedMinor + tipMinor
            // Fully paid already (and no tip): there is nothing to keep, so nothing is
            // recorded at all — no zero-amount row, no consumed key, no audit event.
            if (keptMinor == 0L) return@withTransaction Outcome.Ok(settlement)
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
            if (rowId == -1L) return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
            // Loyalty: the session's customer earns one point per whole pound of the
            // bill-applied part (the tip never earns). A session with no customer
            // earns nothing. The award is in the same transaction as the payment.
            val earned = if (appliedMinor > 0) {
                session.customerId?.let { Loyalty.earned(appliedMinor) } ?: 0
            } else {
                0
            }
            if (earned > 0) session.customerId?.let { customers.addPoints(it, earned) }
            audit.log(
                AuditAction.PAYMENT_ADDED,
                "session",
                sessionId,
                "amount=$keptMinor; handed=${amount.minor}; change=${amount.minor - keptMinor}; method=$method; tip=$tipMinor; points=$earned",
            )
            if (appliedMinor == 0L) return@withTransaction Outcome.Ok(settlement) // tip only
            Outcome.Ok(settlement.withPayment(Money(appliedMinor)))
        }
    }

    /**
     * Voids one session payment: the money goes back to the customer, the bill is owed again,
     * and the voided payment stops counting in collected money, tips and outstanding — the
     * same exclusion the sale void already gives sale payments. A payment that is already
     * voided, or that belongs to a sale, is refused. A payment from a day that is already
     * closed cannot be voided: reopen the day first.
     */
    suspend fun voidSessionPayment(paymentId: Long): Outcome<Unit> = syncPolicy.mirrorBlock() ?:
        db.withTransaction<Outcome<Unit>> {
            val payment = payments.get(paymentId)
                ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (payment.sessionId == null || payment.voidedAtWall != null) {
                return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            }
            if (db.isClosedDay(businessDateOf(payment.paidAtWall))) {
                return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)
            }
            payments.update(payment.copy(voidedAtWall = time.wallMillis()))
            // Loyalty: the points this payment earned come back. The clamp in
            // addPoints keeps the balance at zero when they were already spent.
            val customerId = sessions.get(payment.sessionId)?.customerId
            val revoked = if (customerId != null) {
                Loyalty.earned(payment.amountMinor - payment.tipMinor)
            } else {
                0
            }
            if (revoked > 0) customerId?.let { customers.addPoints(it, -revoked) }
            audit.log(
                AuditAction.PAYMENT_VOIDED,
                "payment",
                paymentId,
                "session=${payment.sessionId}; amount=${payment.amountMinor}; tip=${payment.tipMinor}; " +
                    "method=${payment.method}; pointsRevoked=$revoked",
            )
            Outcome.Ok(Unit)
        }
}
