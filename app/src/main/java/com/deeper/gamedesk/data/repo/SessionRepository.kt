package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.BillingEngine
import com.deeper.gamedesk.billing.Invoice
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.PlannedTime
import com.deeper.gamedesk.billing.SessionClock
import com.deeper.gamedesk.billing.SessionClockState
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
        val state = session.safeClockState()
        if (state.status != SessionStatus.RUNNING) {
            // The stored running mark was partly missing, so the current segment cannot
            // be measured: pausing just repairs the row at its accumulated time (S4).
            sessions.update(session.withClock(state))
            sessions.insertPause(SessionPause(sessionId = session.id, pausedAtWall = time.wallMillis()))
            return@withTransaction Outcome.Ok(Unit)
        }
        val next = SessionClock.pause(state, time)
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
        val state = session.safeClockState()
        if (state.status != SessionStatus.RUNNING) {
            // The stored running mark was partly missing (S4), so the session is read
            // as paused at its accumulated time: repair the row, and if that time
            // already reached the planned end the automatic stop applies there.
            val stopped = state.accumulatedMillis >= planned
            val repaired = if (stopped) state.copy(accumulatedMillis = planned) else state
            sessions.update(session.withClock(repaired).copy(autoStop = session.autoStop && !stopped))
            sessions.insertPause(SessionPause(sessionId = session.id, pausedAtWall = time.wallMillis()))
            if (stopped) {
                audit.log(AuditAction.SESSION_AUTO_STOPPED, "session", session.id, "planned=$planned")
            }
            return@withTransaction Outcome.Ok(stopped)
        }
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
        val next = SessionClock.resume(session.safeClockState(), time)
        sessions.update(session.withClock(next))
        sessions.closeOpenPause(session.id, time.wallMillis())
        Outcome.Ok(Unit)
    }

    /**
     * Ends the session: fixes the play time and the bill, and frees the station. Collecting money
     * is a separate step (see PaymentRepository), so a bill can be paid in parts or left as debt.
     * When the automatic stop is armed, the play time is capped at the planned end even if the
     * automatic stop itself missed — the customer is never billed past the planned end. A
     * session ending on a day that is already closed is refused: reopen the day first.
     */
    suspend fun finish(sessionId: Long, discount: Money = Money.ZERO): Outcome<FinishedSession> =
        db.withTransaction<Outcome<FinishedSession>> {
            val session = sessions.get(sessionId)
                ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (session.status == SessionStatus.COMPLETED) {
                return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            }
            if (db.isClosedDay(businessDateOf(time.wallMillis()))) {
                return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)
            }
            // The bill is computed from stored pricing and clock values, and every step
            // uses overflow-checked arithmetic: an absurd stored rate (or a hand-edited
            // row) overflows instead of producing a bill (S3). That is reported as a
            // failed finish — the stored session cannot be billed as it stands — rather
            // than escaping as a crash; nothing has been written yet, so the session
            // stays open and the owner can correct the rate. There is no Outcome for an
            // overflow, so INVALID_STATE is the closest reason.
            val next: SessionClockState
            val playCharge: Money
            val itemsTotal: Money
            val invoice: Invoice
            try {
                val finished = SessionClock.finish(session.safeClockState(), time)
                val cappedMillis = PlannedTime.cappedActiveMillis(
                    session.plannedMillis,
                    session.autoStop,
                    finished.accumulatedMillis,
                )
                next = finished.copy(accumulatedMillis = cappedMillis)
                playCharge = BillingEngine.sessionCharge(next.accumulatedMillis, session.pricing)
                itemsTotal = Money(items.activeTotal(session.id))
                if (discount.isNegative || discount > playCharge + itemsTotal) {
                    return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
                }
                invoice = BillingEngine.buildInvoice(playCharge, itemsTotal, discount)
            } catch (e: ArithmeticException) {
                return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            }

            sessions.closeOpenPause(session.id, time.wallMillis())
            sessions.update(
                session.withClock(next).copy(
                    playChargeMinor = playCharge.minor,
                    discountMinor = discount.minor,
                    totalMinor = invoice.total.minor,
                ),
            )
            // The station normally holds exactly this session (S6). If it does not —
            // it was already released, or it holds another session — that mismatch is
            // surfaced in the audit log instead of being silently ignored.
            val stationBeforeRelease = stations.get(session.stationId)
            val released = stations.release(session.stationId, session.id)

            if (discount.isPositive) {
                audit.log(AuditAction.DISCOUNT_APPLIED, "session", session.id, "discount=${discount.minor}")
            }
            audit.log(
                AuditAction.SESSION_FINISHED,
                "session",
                session.id,
                "activeMillis=${next.accumulatedMillis}; total=${invoice.total.minor}" +
                    if (released != 1) {
                        "; stationRelease=0; stationActiveSessionId=${stationBeforeRelease?.activeSessionId}"
                    } else {
                        ""
                    },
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

    /**
     * Reads the session's timer state, tolerating a stored row whose timer columns
     * disagree (S4): a RUNNING row with only part of its running-since mark, a row
     * with an end mark it should not have, or a negative accumulated time. Only a
     * hand-edited backup restore can write one — the app always writes the three
     * mark columns together — but such a row must not throw on read. The status and
     * the accumulated time are the trustworthy parts; a contradictory mark is
     * dropped and the session is read as paused at its accumulated time (never
     * below zero). The row is repaired the next time the session is written.
     * Callers that need a running state check the returned state's status: a
     * paused result for a row stored as RUNNING means the row was repaired, not
     * paused by the owner.
     */
    private fun Session.safeClockState(): SessionClockState = try {
        clockState()
    } catch (e: IllegalArgumentException) {
        SessionClockState(
            status = SessionStatus.PAUSED,
            startedAtWallMillis = startedAtWall,
            accumulatedMillis = accumulatedMillis.coerceAtLeast(0L),
            runningSince = null,
            endedAtWallMillis = null,
        )
    }
}
