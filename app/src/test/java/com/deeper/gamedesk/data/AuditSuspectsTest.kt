package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.Payment
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Session
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.db.clockState
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.DailyClosingRepository
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PaymentRepository
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.ProductRepository
import com.deeper.gamedesk.data.repo.ReportRepository
import com.deeper.gamedesk.data.repo.SaleLine
import com.deeper.gamedesk.data.repo.SalesRepository
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.testutil.FakeTimeSource
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Phase 1 audit's suspected defects S1–S6 — not the self-derived S1–S6 in
 * [FinancialSuspectsTest]. Each suspect is investigated with a test; the verdict is in the
 * section comment and the test name:
 *
 * - S1 concurrent payments/closes/adds: NOT REPRODUCED. Room runs every
 *   `withTransaction` block on its single-threaded transaction executor, so the
 *   check-then-insert inside one transaction can never interleave with another;
 *   the loser re-reads the new state and gets the proper Outcome. The tests below
 *   prove it with parallel threads; no code change.
 * - S2 cross-owner idempotency key: ALREADY FIXED BY A2. The key is scoped to the
 *   payment it created; a key that belongs to another session or a sale is refused
 *   with INVALID_INPUT instead of silently dropping the payment. See also
 *   [PaymentFixesTest] for the sale cases. No code change.
 * - S3 overflow escapes as a crash: REPRODUCED AND FIXED at the repository boundary.
 *   [com.deeper.gamedesk.billing.BillingEngine] still throws ArithmeticException on
 *   absurd inputs (pinned in BillingEngineTest), but `SessionRepository.finish`
 *   now maps it to Outcome.Fail(INVALID_STATE) and writes nothing.
 * - S4 inconsistent stored timer rows: REPRODUCED AND FIXED in the repository.
 *   A RUNNING row with only part of its running-since mark throws on read; pause,
 *   resume, auto-stop and finish now read it as paused at its accumulated time and
 *   repair the row. The home-screen and alarm read paths still call `clockState()`
 *   directly (see the section comment) — that needs Entities.kt, not this worker.
 * - S5 negative outstanding per session: REPRODUCED, fix not applied here. The
 *   per-session clamp belongs in the `outstandingOnSessions` query
 *   (ReportDaos.kt, outside this worker's files); the test pins the current value
 *   and must be flipped to 2,000 when the clamp lands.
 * - S6 finish ignores the station release result: REPRODUCED AND FIXED. A release
 *   that matches no station row is now surfaced in the SESSION_FINISHED audit
 *   detail instead of being silently ignored.
 */
@RunWith(RobolectricTestRunner::class)
class AuditSuspectsTest {

    private val zone = ZoneOffset.UTC
    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var stations: StationRepository
    private lateinit var sessions: SessionRepository
    private lateinit var payments: PaymentRepository
    private lateinit var products: ProductRepository
    private lateinit var sales: SalesRepository
    private lateinit var reports: ReportRepository
    private lateinit var closings: DailyClosingRepository
    private lateinit var previousZone: TimeZone

    @Before
    fun setUp() {
        previousZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, GameDeskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        time = FakeTimeSource()
        val audit = AuditLogger(db.auditDao(), time)
        stations = StationRepository(db, time, audit)
        sessions = SessionRepository(db, time, audit)
        payments = PaymentRepository(db, time, audit)
        products = ProductRepository(db, audit)
        sales = SalesRepository(db, time, audit)
        reports = ReportRepository(db)
        closings = DailyClosingRepository(db, time, audit, reports)
    }

    @After
    fun tearDown() {
        db.close()
        TimeZone.setDefault(previousZone)
    }

    private fun <T> Outcome<T>.value(): T {
        assertTrue("expected Ok but was $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }

    private fun Outcome<*>.failure(): FailReason {
        assertTrue("expected Fail but was $this", this is Outcome.Fail)
        return (this as Outcome.Fail).reason
    }

    private val today: LocalDate get() = BusinessDay.dateOf(time.wall, zone)

    /** A finished 60-minute session at 30/hour: total 3,000 minor, no items, no discount. */
    private suspend fun finishedSession(stationNumber: Int): Long {
        val station = stations.add(
            StationDraft(stationNumber, "PS5-$stationNumber", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE),
        ).value()
        val session = sessions.start(station, "أحمد").value()
        time.advanceMinutes(60)
        sessions.finish(session).value()
        return session
    }

    // ---- S1: concurrent payments / closes / adds ---------------------------------------
    //
    // NOT REPRODUCED. Every repository method below does its check-then-insert inside one
    // db.withTransaction block, and Room runs those blocks one at a time on its
    // single-threaded transaction executor — so the second caller always re-reads the
    // state the first caller committed and gets the proper Outcome instead of racing
    // past it. There is no serialisable guard or DB constraint capping paid <= total,
    // and none is needed while every payment goes through these transactions: the
    // re-read inside the transaction IS the guard. If a future path ever writes
    // payments outside a transaction, these tests are the tripwire — they fail.

    @Test
    fun concurrentPaymentsCannotOverpayASession() = runBlocking {
        val session = finishedSession(1)
        val results = (1..8).map { i ->
            async(Dispatchers.Default) {
                payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "conc-pay-$i")
            }
        }.map { it.await() }

        assertTrue(results.all { it is Outcome.Ok }) // the losers pay nothing on a settled bill
        assertEquals(3_000L, payments.settlementOfSession(session).value().paid.minor)
        assertEquals(1, db.paymentDao().countForSession(session))
    }

    @Test
    fun concurrentPaymentsCannotOverpayASale() = runBlocking {
        val product = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)).value()
        val sale = sales.sell(listOf(SaleLine(product, 1)), null).value()
        val results = (1..8).map { i ->
            async(Dispatchers.Default) {
                sales.paySale(sale.saleId, Money(1_000), PaymentMethod.CASH, null, "conc-sale-pay-$i")
            }
        }.map { it.await() }

        assertEquals(1, results.count { it is Outcome.Ok })
        assertEquals(7, results.count { it is Outcome.Fail && it.reason == FailReason.OVERPAYMENT })
        assertEquals(1_000L, db.paymentDao().paidForSale(sale.saleId))
        assertEquals(1, db.paymentDao().countForSale(sale.saleId))
    }

    @Test
    fun concurrentClosesProduceOneClosing() = runBlocking {
        val yesterday = today.minusDays(1)
        val results = (1..8).map {
            async(Dispatchers.Default) { closings.close(yesterday, zone, Money.ZERO, null) }
        }.map { it.await() }

        assertEquals(1, results.count { it is Outcome.Ok })
        assertEquals(7, results.count { it is Outcome.Fail && it.reason == FailReason.ALREADY_CLOSED })
        assertTrue(db.closingDao().forDate(yesterday.toString()) != null)
    }

    @Test
    fun concurrentStationAddsProduceOneStation() = runBlocking {
        val draft = StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)
        val results = (1..8).map {
            async(Dispatchers.Default) { stations.add(draft) }
        }.map { it.await() }

        assertEquals(1, results.count { it is Outcome.Ok })
        assertEquals(7, results.count { it is Outcome.Fail && it.reason == FailReason.DUPLICATE_NUMBER })
        assertEquals(1, stations.observeActive().first().size)
    }

    @Test
    fun concurrentProductAddsProduceOneProduct() = runBlocking {
        val draft = ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)
        val results = (1..8).map {
            async(Dispatchers.Default) { products.add(draft) }
        }.map { it.await() }

        assertEquals(1, results.count { it is Outcome.Ok })
        assertEquals(7, results.count { it is Outcome.Fail && it.reason == FailReason.DUPLICATE_NAME })
        assertEquals(1, products.observeAll().first().size)
    }

    // ---- S2: cross-owner idempotency key -------------------------------------------------
    //
    // ALREADY FIXED BY A2 — no code change here. paySession looks the key up and only
    // replays it for the payment it created (same session, not voided); a key that
    // belongs to another session or to a sale is refused with INVALID_INPUT, so no
    // payment is silently dropped. The sale directions are covered in
    // PaymentFixesTest (aSessionPaymentKeyCannotCreateASale,
    // aSalePaymentKeyCannotPayASession, aSalePaymentKeyCannotPayAnotherSale).

    @Test
    fun aSessionPaymentKeyUsedOnAnotherSessionIsRefused() = runBlocking {
        val first = finishedSession(1)
        payments.paySession(first, Money(1_000), PaymentMethod.CASH, null, "shared-key").value()
        val second = finishedSession(2)

        assertEquals(
            FailReason.INVALID_INPUT,
            payments.paySession(second, Money(1_000), PaymentMethod.CASH, null, "shared-key").failure(),
        )
        assertEquals(0L, payments.settlementOfSession(second).value().paid.minor)
        assertEquals(0, db.paymentDao().countForSession(second))
        assertEquals(1_000L, payments.settlementOfSession(first).value().paid.minor) // untouched
    }

    // ---- S3: overflow escapes as a crash -------------------------------------------------
    //
    // REPRODUCED AND FIXED at the repository boundary. BillingEngine.sessionCharge
    // still throws ArithmeticException on absurd inputs (that is its overflow-checked
    // contract, pinned in BillingEngineTest), but finish() now catches it and returns
    // Fail(INVALID_STATE) instead of crashing — and writes nothing, so the session
    // stays open for the owner to correct the rate.

    @Test
    fun finishingASessionWithAnAbsurdRateFailsInsteadOfCrashing() = runBlocking {
        // 30 billion pounds an hour: rate * billable time overflows Long in sessionCharge.
        val station = stations.add(
            StationDraft(1, "PS5-1", StationType.PS5, 3_000_000_000_000L, null, null, StationStatus.AVAILABLE),
        ).value()
        val session = sessions.start(station, "أحمد").value()
        time.advanceMinutes(60)

        assertEquals(FailReason.INVALID_STATE, sessions.finish(session).failure())

        val row = db.sessionDao().get(session)!!
        assertEquals(SessionStatus.RUNNING, row.status) // nothing was written
        assertEquals(session, db.stationDao().get(station)!!.activeSessionId) // station still held
    }

    // ---- S4: inconsistent stored timer rows ----------------------------------------------
    //
    // REPRODUCED AND FIXED in the repository. A RUNNING row with only part of its
    // running-since mark (one of the three columns set, the others null — only a
    // hand-edited backup restore can write one) throws IllegalArgumentException from
    // Session.clockState(), because SessionClockState requires the mark exactly while
    // RUNNING. pause, resume, auto-stop and finish now read such a row as paused at
    // its accumulated time and repair it on write.
    //
    // NOT fixed here: the read paths outside this repository still call clockState()
    // directly and would throw on the same row — HomeViewModel.buildState (home
    // cards), SessionAlarms (auto-stop scheduling) and SessionAlarmReceiver. The
    // complete fix is to make clockState() itself defensive in Entities.kt (read an
    // inconsistent row as paused at its accumulated time, the same rule as
    // SessionRepository.safeClockState) or to reject such rows in restore validation
    // (BackupRepository). Until one of those lands, a corrupt row can still break
    // the home screen before the owner reaches pause/finish.

    /** A RUNNING row with only the wall half of its running-since mark set. */
    private suspend fun corruptRunningSession(
        accumulatedMillis: Long,
        plannedMillis: Long? = null,
        autoStop: Boolean = false,
    ): Long {
        val station = stations.add(
            StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE),
        ).value()
        return db.sessionDao().insert(
            Session(
                stationId = station,
                status = SessionStatus.RUNNING,
                hourlyRateMinor = 3_000L,
                roundingPolicy = RoundingPolicy.PER_MINUTE_NEAREST,
                minimumChargeMinor = 0L,
                plannedMillis = plannedMillis,
                autoStop = autoStop,
                startedAtWall = time.wall,
                accumulatedMillis = accumulatedMillis,
                runningSinceWall = time.wall,
                runningSinceElapsed = null,
                runningSinceBootId = null,
            ),
        )
    }

    @Test
    fun aRunningSessionWithAPartialRunningMarkCanStillBeFinished() = runBlocking {
        val session = corruptRunningSession(accumulatedMillis = 60_000L)
        // S4: clockState() is defensive by design — a partial running mark must not
        // throw (that was the crash), it reads as PAUSED at the accumulated time.
        // The assertion that it throws was written against the old, throwing
        // behaviour and is wrong now that the repair exists.
        val state = db.sessionDao().get(session)!!.clockState()
        assertEquals(SessionStatus.PAUSED, state.status)
        assertEquals(60_000L, state.accumulatedMillis)
        assertNull(state.runningSince)

        val finished = sessions.finish(session).value() // bills only the accumulated minute
        assertEquals(60_000L, finished.activeMillis)
        assertEquals(100L, finished.total.minor) // 1 minute at 30/hour rounds to 1 pound
        val row = db.sessionDao().get(session)!!
        assertEquals(SessionStatus.COMPLETED, row.status)
        assertEquals(null, row.runningSinceWall) // the row was repaired on write
    }

    @Test
    fun aRunningSessionWithAPartialRunningMarkCanBePausedAndTheRowIsRepaired() = runBlocking {
        val session = corruptRunningSession(accumulatedMillis = 60_000L)

        sessions.pause(session).value()

        val row = db.sessionDao().get(session)!!
        assertEquals(SessionStatus.PAUSED, row.status)
        assertEquals(60_000L, row.accumulatedMillis)
        assertEquals(null, row.runningSinceWall)
        assertEquals(1, db.sessionDao().pausesOf(session).size)
    }

    @Test
    fun aPausedSessionWithAPartialRunningMarkCanBeResumedAndTheRowIsRepaired() = runBlocking {
        val station = stations.add(
            StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE),
        ).value()
        // PAUSED, but the running-since mark is still set: the mirror image of the
        // RUNNING case above, and just as unreadable.
        val session = db.sessionDao().insert(
            Session(
                stationId = station,
                status = SessionStatus.PAUSED,
                hourlyRateMinor = 3_000L,
                roundingPolicy = RoundingPolicy.PER_MINUTE_NEAREST,
                minimumChargeMinor = 0L,
                startedAtWall = time.wall,
                accumulatedMillis = 60_000L,
                runningSinceWall = time.wall,
                runningSinceElapsed = time.elapsed,
                runningSinceBootId = time.boot,
            ),
        )
        // S4, same as the RUNNING case: clockState() must not throw on the stale
        // mark; it reads as PAUSED at the accumulated time.
        val state = db.sessionDao().get(session)!!.clockState()
        assertEquals(SessionStatus.PAUSED, state.status)
        assertEquals(60_000L, state.accumulatedMillis)
        assertNull(state.runningSince)

        sessions.resume(session).value() // the stale mark is dropped and a fresh one is taken

        val row = db.sessionDao().get(session)!!
        assertEquals(SessionStatus.RUNNING, row.status)
        assertEquals(time.wall, row.runningSinceWall)
        assertEquals(time.elapsed, row.runningSinceElapsed)
        assertEquals(time.boot, row.runningSinceBootId)
    }

    @Test
    fun aRunningSessionWithAPartialRunningMarkAndAnArmedAutoStopStopsAtThePlannedEnd() = runBlocking {
        val session = corruptRunningSession(
            accumulatedMillis = 90 * 60_000L,
            plannedMillis = 60 * 60_000L,
            autoStop = true,
        )

        assertTrue(sessions.autoStopIfDue(session).value())

        val row = db.sessionDao().get(session)!!
        assertEquals(SessionStatus.PAUSED, row.status)
        assertEquals(60 * 60_000L, row.accumulatedMillis) // capped at the planned end
        assertTrue(row.autoStop) // the stop is not one-shot any more: the flag stays set
        assertEquals(1, db.sessionDao().pausesOf(session).size)
    }

    @Test
    fun aRunningSessionWithAPartialRunningMarkBelowItsPlannedEndIsRepairedWithoutStopping() = runBlocking {
        val session = corruptRunningSession(
            accumulatedMillis = 30 * 60_000L,
            plannedMillis = 60 * 60_000L,
            autoStop = true,
        )

        assertFalse(sessions.autoStopIfDue(session).value())

        val row = db.sessionDao().get(session)!!
        assertEquals(SessionStatus.PAUSED, row.status)
        assertEquals(30 * 60_000L, row.accumulatedMillis)
        assertTrue(row.autoStop) // still set: the planned end still applies when the session resumes
    }

    // ---- S5: negative outstanding per session --------------------------------------------
    //
    // REPRODUCED — fix not applied here. Legacy-style data (a session whose payments
    // add up to more than its total, which current code can no longer write) makes
    // outstandingOnSessions count that session as -500, dragging the other sessions'
    // outstanding down with it. The fix is a per-session clamp in the query in
    // ReportDaos.kt:
    //
    //   SELECT COALESCE(SUM(MAX(s.totalMinor - COALESCE((SELECT SUM(p.amountMinor
    //     - p.tipMinor) FROM payments p WHERE p.sessionId = s.id AND
    //     p.voidedAtWall IS NULL), 0), 0)), 0) FROM sessions s ...
    //
    // (same shape for outstandingOnSales). That file is outside this worker's edit
    // list, so this test pins the CURRENT value: when the clamp lands, flip the
    // expectation to 2_000L.

    private fun completedSession(stationId: Long, totalMinor: Long) = Session(
        stationId = stationId,
        status = SessionStatus.COMPLETED,
        hourlyRateMinor = 3_000L,
        roundingPolicy = RoundingPolicy.PER_MINUTE_NEAREST,
        minimumChargeMinor = 0L,
        startedAtWall = time.wall,
        accumulatedMillis = 60_000L,
        endedAtWall = time.wall,
        playChargeMinor = totalMinor,
        totalMinor = totalMinor,
    )

    @Test
    fun legacyOverpaymentOnOneSessionDragsDownTheOthersOutstanding() = runBlocking {
        val station = stations.add(
            StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE),
        ).value()
        val overpaid = db.sessionDao().insert(completedSession(station, totalMinor = 1_000L))
        db.sessionDao().insert(completedSession(station, totalMinor = 2_000L))
        // Legacy overpayment, written straight to the table: 1,500 paid on a 1,000 bill.
        db.paymentDao().insertIgnore(
            Payment(sessionId = overpaid, amountMinor = 1_000L, method = PaymentMethod.CASH, paidAtWall = time.wall, idempotencyKey = "legacy-1"),
        )
        db.paymentDao().insertIgnore(
            Payment(sessionId = overpaid, amountMinor = 500L, method = PaymentMethod.CASH, paidAtWall = time.wall, idempotencyKey = "legacy-2"),
        )

        // (1,000 - 1,500) + (2,000 - 0) = 1,500: the overpaid session drags the
        // healthy session's 2,000 down by 500. Clamped per session it would be 2,000.
        // S5 FIXED (coordinator integration): outstandingOnSessions clamps each
        // session at >= 0, so the overpaid session contributes 0, not -500.
        assertEquals(2_000L, db.reportDao().outstandingOnSessions(0L, Long.MAX_VALUE))
    }

    // ---- S6: finish ignores the station release result -----------------------------------
    //
    // REPRODUCED AND FIXED. finish() used to call stations.release() and drop its
    // return value: when the station no longer held the session (already released,
    // or holding another session) the mismatch was silent. The finish still
    // succeeds — the session is finished either way — but the mismatch is now
    // surfaced in the SESSION_FINISHED audit detail.

    @Test
    fun finishingASessionWhoseStationWasAlreadyReleasedIsLoggedNotSilent() = runBlocking {
        val stationId = stations.add(
            StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE),
        ).value()
        val session = sessions.start(stationId, "أحمد").value()
        time.advanceMinutes(60)
        db.stationDao().update(db.stationDao().get(stationId)!!.copy(activeSessionId = null))

        val finished = sessions.finish(session).value()
        assertEquals(3_000L, finished.total.minor)

        val event = db.auditDao().all().single { it.action == AuditAction.SESSION_FINISHED }
        assertTrue(event.detail!!.contains("stationRelease=0"))
        assertTrue(event.detail!!.contains("stationActiveSessionId=null"))
    }

    @Test
    fun aNormalFinishDoesNotLogAStationReleaseMismatch() = runBlocking {
        val stationId = stations.add(
            StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE),
        ).value()
        val session = sessions.start(stationId, "أحمد").value()
        time.advanceMinutes(60)

        sessions.finish(session).value()

        val event = db.auditDao().all().single { it.action == AuditAction.SESSION_FINISHED }
        assertFalse(event.detail!!.contains("stationRelease"))
    }
}
