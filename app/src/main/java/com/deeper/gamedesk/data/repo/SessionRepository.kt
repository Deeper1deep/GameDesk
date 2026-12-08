package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.BillingEngine
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.PlannedTime
import com.deeper.gamedesk.billing.SessionClock
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.Session
import com.deeper.gamedesk.data.db.SessionPause
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.clockState
import com.deeper.gamedesk.data.db.pricing
import com.deeper.gamedesk.data.db.withClock
import kotlinx.coroutines.flow.Flow

/** The final bill of a finished session. Payments are recorded separately against it. */
data class FinishedSession(
    val sessionId: Long,
    val activeMillis: Long,
    val playCharge: Money,
    val itemsTotal: Money,
    val discount: Money,
    val total: Money,
)

class SessionRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
) {
    private val stations = db.stationDao()
    private val sessions = db.sessionDao()
    private val items = db.sessionItemDao()
    private val settings = db.settingsDao()

    private class StationTaken : RuntimeException()

    fun observeOpen(): Flow<List<Session>> = sessions.observeOpen()

    /** Revenue of sessions that ENDED in [fromWall, toWall). Revenue belongs to the day a session ends. */
    fun observeRevenueBetween(fromWall: Long, toWall: Long): Flow<Long> =
        sessions.observeRevenueBetween(fromWall, toWall)

    suspend fun get(sessionId: Long): Session? = sessions.get(sessionId)

    /**
     * Starts a session, optionally with a planned duration ([plannedMillis]) shown as a countdown.
     * With [autoStop] the timer stops by itself at the planned end (see [autoStopIfDue]).
     * The station is claimed with a compare-and-set UPDATE inside the same transaction as the
     * insert, so two taps (or two threads) can never open two sessions on one station; the loser
     * is rolled back completely.
     */
    suspend fun start(
        stationId: Long,
        customerName: String?,
        plannedMillis: Long? = null,
        autoStop: Boolean = false,
    ): Outcome<Long> {
        if (plannedMillis != null && plannedMillis <= 0) return Outcome.Fail(FailReason.INVALID_INPUT)
        return try {
            db.withTransaction<Outcome<Long>> {
                val station = stations.get(stationId)
                    ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
                if (station.archived || station.status != StationStatus.AVAILABLE) {
                    return@withTransaction Outcome.Fail(FailReason.STATION_UNAVAILABLE)
                }
                if (station.activeSessionId != null) {
                    return@withTransaction Outcome.Fail(FailReason.STATION_BUSY)
                }
                val defaults = settings.get() ?: ShopSettings()
                val clock = SessionClock.start(time)
                val sessionId = sessions.insert(
                    Session(
                        stationId = station.id,
                        customerName = customerName?.trim()?.takeIf { it.isNotEmpty() },
                        status = clock.status,
                        // Prices are copied now and never read from the station again.
                        hourlyRateMinor = station.hourlyRateMinor,
                        roundingPolicy = station.roundingPolicy ?: defaults.roundingPolicy,
                        minimumChargeMinor = station.minimumChargeMinor ?: defaults.minimumChargeMinor,
                        plannedMillis = plannedMillis,
                        autoStop = autoStop && plannedMillis != null,
                        startedAtWall = clock.startedAtWallMillis,
                        accumulatedMillis = clock.accumulatedMillis,
                    ).withClock(clock),
                )
                if (stations.claim(station.id, sessionId) != 1) throw StationTaken()
                Outcome.Ok(sessionId)
            }
        } catch (e: StationTaken) {
            Outcome.Fail(FailReason.STATION_BUSY)
        }
    }

    suspend fun pause(sessionId: Long): Outcome<Unit> = db.withTransaction<Outcome<Unit>> {
        val session = sessions.get(sessionId)
            ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        if (session.status != SessionStatus.RUNNING) {
            return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
        }
        val next = SessionClock.pause(session.clockState(), time)
        sessions.update(session.withClock(next))
        sessions.insertPause(SessionPause(sessionId = session.id, pausedAtWall = time.wallMillis()))
        Outcome.Ok(Unit)
    }

    /**
     * Stops the timer of a running session whose planned time is over and whose automatic stop is
     * armed. The session is paused with its play time capped at exactly the planned duration, even
     * if this is only noticed much later. It then waits to be finished and paid as usual.
     * Returns Ok(true) if it stopped the session, Ok(false) if there was nothing to do. Safe to
     * call any number of times from the screen, the alarm or a retry.
     */
    suspend fun autoStopIfDue(sessionId: Long): Outcome<Boolean> = db.withTransaction<Outcome<Boolean>> {
        val session = sessions.get(sessionId)
            ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        val planned = session.plannedMillis
        if (session.status != SessionStatus.RUNNING || planned == null || !session.autoStop) {
            return@withTransaction Outcome.Ok(false)
        }
        val state = session.clockState()
        val active = SessionClock.activeMillis(state, time)
        if (!PlannedTime.autoStopDue(planned, session.autoStop, active)) {
            return@withTransaction Outcome.Ok(false)
        }
        val next = PlannedTime.pauseAtPlannedEnd(state, time, planned)
        // One-shot: if the owner resumes on purpose, the extra time is billed and not stopped again.
        sessions.update(session.withClock(next).copy(autoStop = false))
        sessions.insertPause(
            SessionPause(sessionId = session.id, pausedAtWall = time.wallMillis() - (active - planned)),
        )
        audit.log(AuditAction.SESSION_AUTO_STOPPED, "session", session.id, "planned=$planned")
        Outcome.Ok(true)
    }

    suspend fun resume(sessionId: Long): Outcome<Unit> = db.withTransaction<Outcome<Unit>> {
        val session = sessions.get(sessionId)
            ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        if (session.status != SessionStatus.PAUSED) {
            return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
        }
        val next = SessionClock.resume(session.clockState(), time)
        sessions.update(session.withClock(next))
        sessions.closeOpenPause(session.id, time.wallMillis())
        Outcome.Ok(Unit)
    }

    /**
     * Ends the session: fixes the play time and the bill, and frees the station. Collecting money
     * is a separate step (see PaymentRepository), so a bill can be paid in parts or left as debt.
     */
    suspend fun finish(sessionId: Long, discount: Money = Money.ZERO): Outcome<FinishedSession> =
        db.withTransaction<Outcome<FinishedSession>> {
            val session = sessions.get(sessionId)
                ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (session.status == SessionStatus.COMPLETED) {
                return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            }
            val next = SessionClock.finish(session.clockState(), time)
            val playCharge = BillingEngine.sessionCharge(next.accumulatedMillis, session.pricing)
            val itemsTotal = Money(items.activeTotal(session.id))
            if (discount.isNegative || discount > playCharge + itemsTotal) {
                return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
            }
            val invoice = BillingEngine.buildInvoice(playCharge, itemsTotal, discount)

            sessions.closeOpenPause(session.id, time.wallMillis())
            sessions.update(
                session.withClock(next).copy(
                    playChargeMinor = playCharge.minor,
                    discountMinor = discount.minor,
                    totalMinor = invoice.total.minor,
                ),
            )
            stations.release(session.stationId, session.id)

            if (discount.isPositive) {
                audit.log(AuditAction.DISCOUNT_APPLIED, "session", session.id, "discount=${discount.minor}")
            }
            audit.log(
                AuditAction.SESSION_FINISHED,
                "session",
                session.id,
                "activeMillis=${next.accumulatedMillis}; total=${invoice.total.minor}",
            )
            Outcome.Ok(
                FinishedSession(
                    sessionId = session.id,
                    activeMillis = next.accumulatedMillis,
                    playCharge = playCharge,
                    itemsTotal = itemsTotal,
                    discount = discount,
                    total = invoice.total,
                ),
            )
        }
}
