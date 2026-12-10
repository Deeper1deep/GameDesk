package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.testutil.FakeTimeSource
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the planned-session extension behaviour (A4): when a session
 * reaches its planned end the timer stops and the bill stops with it; the owner can
 * extend the session from the session screen by 30 minutes, one hour, or a custom
 * amount; the bill grows by exactly the time that was added. All tests run on a real
 * in-memory Room database at 30/hour, so 60 minutes bills 3,000 minor and 30 minutes
 * bills 1,500 minor.
 */
@RunWith(RobolectricTestRunner::class)
class SessionExtensionTest {

    private val minute = 60_000L
    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var stations: StationRepository
    private lateinit var sessions: SessionRepository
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

    private suspend fun station(): Long =
        stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()

    private suspend fun auditActions(): List<String> = db.auditDao().all().map { it.action }

    // ---- The four required behaviours -------------------------------------------------

    @Test
    fun reachingThePlannedEndRaisesTheAlertAndStopsBilling() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(75)

        assertTrue(sessions.autoStopIfDue(id).value())

        // The alert: the stop is recorded in the audit log, and the session is paused
        // with its play time capped at exactly the planned end.
        assertTrue(AuditAction.SESSION_AUTO_STOPPED in auditActions())
        val stopped = sessions.get(id)!!
        assertEquals(SessionStatus.PAUSED, stopped.status)
        assertEquals(60 * minute, stopped.accumulatedMillis)

        // Further elapsed time adds nothing to the bill: another hour passes while the
        // session sits stopped, and the bill is still the planned 60 minutes.
        time.advanceMinutes(60)
        val finished = sessions.finish(id).value()
        assertEquals(60 * minute, finished.activeMillis)
        assertEquals(3_000L, finished.playCharge.minor)
        assertEquals(3_000L, finished.total.minor)
    }

    @Test
    fun extendingBy30MinutesStoresTheNewPlanAndBillsExactly30More() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(75)
        assertTrue(sessions.autoStopIfDue(id).value())

        val newPlanned = sessions.extend(id, 30 * minute).value()
        assertEquals(90 * minute, newPlanned)

        // The new planned end is stored, and extending does not resume the session.
        val extended = sessions.get(id)!!
        assertEquals(90 * minute, extended.plannedMillis)
        assertEquals(SessionStatus.PAUSED, extended.status)
        assertTrue(AuditAction.SESSION_EXTENDED in auditActions())

        // The added 30 minutes are played, and the extended plan stops by itself too.
        sessions.resume(id).value()
        time.advanceMinutes(30)
        assertTrue(sessions.autoStopIfDue(id).value())
        val finished = sessions.finish(id).value()
        assertEquals(90 * minute, finished.activeMillis) // 60 planned + exactly 30 added
        assertEquals(4_500L, finished.playCharge.minor)
        assertEquals(4_500L, finished.total.minor)
    }

    @Test
    fun extendingByOneHourStoresTheNewPlanAndBillsExactlyOneHourMore() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(75)
        assertTrue(sessions.autoStopIfDue(id).value())

        val newPlanned = sessions.extend(id, 60 * minute).value()
        assertEquals(120 * minute, newPlanned)

        // The new planned end is stored, and extending does not resume the session.
        val extended = sessions.get(id)!!
        assertEquals(120 * minute, extended.plannedMillis)
        assertEquals(SessionStatus.PAUSED, extended.status)
        assertTrue(AuditAction.SESSION_EXTENDED in auditActions())

        // The added hour is played, and the extended plan stops by itself too.
        sessions.resume(id).value()
        time.advanceMinutes(60)
        assertTrue(sessions.autoStopIfDue(id).value())
        val finished = sessions.finish(id).value()
        assertEquals(120 * minute, finished.activeMillis) // 60 planned + exactly 60 added
        assertEquals(6_000L, finished.playCharge.minor)
        assertEquals(6_000L, finished.total.minor)
    }

    @Test
    fun extendingByACustom45MinutesStoresTheNewPlanAndBillsExactly45More() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(30) // 30 minutes played, 30 left on the plan
        // A custom amount that is not a preset: 45 minutes from the planned end.
        val newPlanned = sessions.extend(id, 45 * minute).value()
        assertEquals(105 * minute, newPlanned) // 60 + 45, from the planned end

        val extended = sessions.get(id)!!
        assertEquals(105 * minute, extended.plannedMillis)

        time.advanceMinutes(75) // 30 already played + 75 more = the full 105-minute plan
        val finished = sessions.finish(id).value()
        assertEquals(105 * minute, finished.activeMillis)
        // 105 minutes at 30/hour is 52.50, and the play charge rounds half-up to
        // the nearest whole pound (BillingEngine.sessionCharge), so the bill is
        // 53.00 — not 52.50. The time added is exact; only the money is rounded.
        assertEquals(5_300L, finished.playCharge.minor)
        assertEquals(5_300L, finished.total.minor)
    }

    @Test
    fun finishingAfterOverrunningWithoutExtendingBillsOnlyThePlannedEnd() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(90)
        val finished = sessions.finish(id).value()
        assertEquals(60 * minute, finished.activeMillis) // not a minute more
        assertEquals(3_000L, finished.playCharge.minor)
        assertEquals(3_000L, finished.total.minor)
    }

    @Test
    fun extendingAfterThePlannedEndHasPassedBillsPlannedPlusAddedAndNotTheGap() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(120) // 60 minutes past the planned end before anyone extends
        assertTrue(sessions.autoStopIfDue(id).value()) // stops at 60 minutes, not 120

        val newPlanned = sessions.extend(id, 30 * minute).value()
        assertEquals(90 * minute, newPlanned)

        sessions.resume(id).value()
        time.advanceMinutes(30)
        val finished = sessions.finish(id).value()
        // Planned 60 + added 30. The 60-minute gap between the planned end and the
        // extension was never played (the session was stopped), so it is not charged.
        assertEquals(90 * minute, finished.activeMillis)
        assertEquals(4_500L, finished.playCharge.minor)
        assertEquals(4_500L, finished.total.minor)
    }

    // ---- Edge cases ---------------------------------------------------------------------

    @Test
    fun extendingAcrossMidnightBillsExactlyThePlanPlusTheExtension() = runBlocking {
        // 23:30 on 2026-12-10 (UTC, fixed by setUp): the 60-minute plan ends at 00:30
        // on 2026-12-11, and the 30-minute extension ends at 01:00. The plan is a
        // duration, not a date, so the midnight crossing changes nothing about billing.
        time.wall = LocalDateTime.of(2026, 12, 10, 23, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(60)
        assertTrue(sessions.autoStopIfDue(id).value())

        val newPlanned = sessions.extend(id, 30 * minute).value()
        assertEquals(90 * minute, newPlanned)

        sessions.resume(id).value()
        time.advanceMinutes(30)
        val finished = sessions.finish(id).value()
        assertEquals(90 * minute, finished.activeMillis)
        assertEquals(4_500L, finished.playCharge.minor)

        // The session really did cross midnight: it started on the 10th and ended on the 11th.
        val row = sessions.get(id)!!
        assertEquals(10, BusinessDay.dateOf(row.startedAtWall, ZoneOffset.UTC).dayOfMonth)
        assertEquals(11, BusinessDay.dateOf(row.endedAtWall!!, ZoneOffset.UTC).dayOfMonth)
    }

    @Test
    fun extendingWhilePausedKeepsTheSessionPausedAndMovesThePlan() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(30)
        sessions.pause(id).value() // paused by hand, mid-plan

        val newPlanned = sessions.extend(id, 30 * minute).value()
        assertEquals(90 * minute, newPlanned)

        // Extending does not resume: the session stays paused until the owner resumes it.
        val extended = sessions.get(id)!!
        assertEquals(90 * minute, extended.plannedMillis)
        assertEquals(SessionStatus.PAUSED, extended.status)

        sessions.resume(id).value()
        time.advanceMinutes(60) // 30 already played + 60 more = the full 90-minute plan
        val finished = sessions.finish(id).value()
        assertEquals(90 * minute, finished.activeMillis)
        assertEquals(4_500L, finished.playCharge.minor)
    }

    @Test
    fun repeatedExtensionsAddUpExactly() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(75)
        assertTrue(sessions.autoStopIfDue(id).value())

        assertEquals(90 * minute, sessions.extend(id, 30 * minute).value())
        assertEquals(120 * minute, sessions.extend(id, 30 * minute).value())
        assertEquals(120 * minute, sessions.get(id)!!.plannedMillis)

        sessions.resume(id).value()
        time.advanceMinutes(60) // 60 already played + 60 more = the full 120-minute plan
        val finished = sessions.finish(id).value()
        assertEquals(120 * minute, finished.activeMillis) // 60 + 30 + 30, exactly
        assertEquals(6_000L, finished.playCharge.minor)
    }

    @Test
    fun extendingWhileRunningCountsFromThePlannedEndNotFromNow() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(30) // 30 minutes played, 30 left on the plan
        val newPlanned = sessions.extend(id, 30 * minute).value()
        // From the planned end (60 + 30 = 90), not from now (30 + 30 = 60).
        assertEquals(90 * minute, newPlanned)
        assertEquals(90 * minute, sessions.get(id)!!.plannedMillis)

        time.advanceMinutes(60) // 30 already played + 60 more = the full 90-minute plan
        val finished = sessions.finish(id).value()
        assertEquals(90 * minute, finished.activeMillis)
        assertEquals(4_500L, finished.playCharge.minor)
    }

    @Test
    fun extendingAfterAlreadyPassingTheNewPlannedEndBillsOnlyTheNewPlan() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(100) // 40 minutes past the planned end, still running
        val newPlanned = sessions.extend(id, 30 * minute).value()
        assertEquals(90 * minute, newPlanned) // 60 + 30, from the planned end
        // The session already played past the new planned end (100 > 90): the finish
        // cap holds at the new plan, so the 10 minutes past it add nothing.
        val finished = sessions.finish(id).value()
        assertEquals(90 * minute, finished.activeMillis)
        assertEquals(4_500L, finished.playCharge.minor)
    }

    @Test
    fun extendingAnOpenEndedSessionIsRefused() = runBlocking {
        val id = sessions.start(station(), "أحمد").value() // no planned duration
        assertEquals(FailReason.INVALID_INPUT, sessions.extend(id, 30 * minute).failure())
        assertEquals(null, sessions.get(id)!!.plannedMillis)
    }

    @Test
    fun extendingByZeroOrLessIsRefused() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        assertEquals(FailReason.INVALID_INPUT, sessions.extend(id, 0L).failure())
        assertEquals(FailReason.INVALID_INPUT, sessions.extend(id, -30 * minute).failure())
        assertEquals(60 * minute, sessions.get(id)!!.plannedMillis) // untouched
    }

    @Test
    fun extendingByACustomZeroMinutesIsRefused() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        // A custom amount of zero minutes is not an extension: refused, plan untouched.
        // (The same refusal for 0 and negative amounts is also covered by
        // extendingByZeroOrLessIsRefused; this names the custom-amount case.)
        assertEquals(FailReason.INVALID_INPUT, sessions.extend(id, 0L).failure())
        assertEquals(60 * minute, sessions.get(id)!!.plannedMillis)
    }

    @Test
    fun extendingAFinishedSessionIsRefused() = runBlocking {
        val id = sessions.start(station(), "أحمد", plannedMillis = 60 * minute).value()
        time.advanceMinutes(10)
        sessions.finish(id).value()
        assertEquals(FailReason.INVALID_STATE, sessions.extend(id, 30 * minute).failure())
    }

    @Test
    fun extendingAnUnknownSessionIsNotFound() = runBlocking {
        assertEquals(FailReason.NOT_FOUND, sessions.extend(999L, 30 * minute).failure())
    }
}
