package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.testutil.FakeTimeSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Sessions with a planned duration, on a real in-memory Room database. A planned session stops at its planned end and never bills past it unless it is extended. */
@RunWith(RobolectricTestRunner::class)
class TimedSessionTest {

    private val minute = 60_000L
    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var stations: StationRepository
    private lateinit var sessions: SessionRepository

    @Before
    fun setUp() {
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
    }

    private fun <T> Outcome<T>.value(): T {
        assertTrue("expected Ok but was $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }

    private fun station(): Long = runBlocking {
        stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, com.deeper.gamedesk.data.db.StationStatus.AVAILABLE))
            .value()
    }

    @Test
    fun theWholePlanIsStoredOnTheSession() = runBlocking {
        val id = sessions.start(station(), null, plannedMillis = 60 * minute).value()
        val session = sessions.get(id)!!
        assertEquals(60 * minute, session.plannedMillis)
        assertTrue(session.autoStop) // a planned session stops at its planned end
    }

    @Test
    fun anOpenSessionHasNoPlan() = runBlocking {
        val id = sessions.start(station(), null, plannedMillis = null).value()
        val session = sessions.get(id)!!
        assertEquals(null, session.plannedMillis)
        assertFalse(session.autoStop)
    }

    @Test
    fun aNonPositivePlanIsRejected() = runBlocking {
        val outcome = sessions.start(station(), null, plannedMillis = 0L)
        assertEquals(FailReason.INVALID_INPUT, (outcome as Outcome.Fail).reason)
    }

    @Test
    fun nothingHappensBeforeThePlannedEnd() = runBlocking {
        val id = sessions.start(station(), null, 60 * minute).value()
        time.advanceMinutes(59)
        assertFalse(sessions.autoStopIfDue(id).value())
        assertEquals(SessionStatus.RUNNING, sessions.get(id)!!.status)
    }

    @Test
    fun theTimerStopsAtExactlyThePlannedEndEvenIfNoticedLate() = runBlocking {
        val id = sessions.start(station(), null, 60 * minute).value()
        time.advanceMinutes(75) // the app was closed and only notices now
        assertTrue(sessions.autoStopIfDue(id).value())
        val stopped = sessions.get(id)!!
        assertEquals(SessionStatus.PAUSED, stopped.status)
        assertEquals(60 * minute, stopped.accumulatedMillis)
        assertTrue(stopped.autoStop) // the stop is not one-shot: the flag stays set
        assertFalse(sessions.autoStopIfDue(id).value()) // calling again does nothing

        time.advanceMinutes(30)
        assertEquals(3_000L, sessions.finish(id).value().total.minor) // billed 60 min, not 105
    }

    @Test
    fun aSessionPastItsPlannedEndStopsAndIsBilledOnlyForThePlan() = runBlocking {
        val id = sessions.start(station(), null, 60 * minute).value()
        time.advanceMinutes(90)
        assertTrue(sessions.autoStopIfDue(id).value())
        val stopped = sessions.get(id)!!
        assertEquals(SessionStatus.PAUSED, stopped.status)
        assertEquals(60 * minute, stopped.accumulatedMillis)
        assertEquals(3_000L, sessions.finish(id).value().total.minor) // 60 min, not 90
    }

    @Test
    fun resumingAfterAnAutomaticStopWithoutExtendingStopsAgainAndBillsOnlyThePlan() = runBlocking {
        val id = sessions.start(station(), null, 60 * minute).value()
        time.advanceMinutes(60)
        assertTrue(sessions.autoStopIfDue(id).value())
        sessions.resume(id).value()
        time.advanceMinutes(10)
        assertTrue(sessions.autoStopIfDue(id).value()) // stopped again at the same planned end
        assertEquals(SessionStatus.PAUSED, sessions.get(id)!!.status)
        assertEquals(3_000L, sessions.finish(id).value().total.minor) // 60 min: the 10 resumed minutes add nothing
    }

    @Test
    fun aPausedOrFinishedSessionIsNeverAutoStopped() = runBlocking {
        val id = sessions.start(station(), null, 60 * minute).value()
        time.advanceMinutes(30)
        sessions.pause(id).value()
        time.advanceMinutes(120)
        assertFalse(sessions.autoStopIfDue(id).value())
        sessions.finish(id).value()
        assertFalse(sessions.autoStopIfDue(id).value())
    }

    @Test
    fun theAutomaticStopIsRecordedInThePauseHistoryAndTheAuditLog() = runBlocking {
        val id = sessions.start(station(), null, 60 * minute).value()
        val startedAt = time.wall
        time.advanceMinutes(75)
        sessions.autoStopIfDue(id).value()
        val pause = db.sessionDao().pausesOf(id).single()
        assertEquals(startedAt + 60 * minute, pause.pausedAtWall) // stamped at the planned end
        assertTrue(AuditAction.SESSION_AUTO_STOPPED in db.auditDao().all().map { it.action })
    }
}
