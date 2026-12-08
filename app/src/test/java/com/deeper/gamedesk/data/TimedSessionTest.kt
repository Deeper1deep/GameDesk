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

/** Sessions with a planned duration and an automatic stop, on a real in-memory Room database. */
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
        val id = sessions.start(station(), null, plannedMillis = 60 * minute, autoStop = true).value()
        val session = sessions.get(id)!!
        assertEquals(60 * minute, session.plannedMillis)
        assertTrue(session.autoStop)
    }

    @Test
    fun anOpenSessionHasNoPlanAndAutoStopIsIgnoredWithoutOne() = runBlocking {
        val id = sessions.start(station(), null, plannedMillis = null, autoStop = true).value()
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
        val id = sessions.start(station(), null, 60 * minute, true).value()
        time.advanceMinutes(59)
        assertFalse(sessions.autoStopIfDue(id).value())
        assertEquals(SessionStatus.RUNNING, sessions.get(id)!!.status)
    }

    @Test
    fun theTimerStopsAtExactlyThePlannedEndEvenIfNoticedLate() = runBlocking {
        val id = sessions.start(station(), null, 60 * minute, true).value()
        time.advanceMinutes(75) // the app was closed and only notices now
        assertTrue(sessions.autoStopIfDue(id).value())
        val stopped = sessions.get(id)!!
        assertEquals(SessionStatus.PAUSED, stopped.status)
        assertEquals(60 * minute, stopped.accumulatedMillis)
        assertFalse(stopped.autoStop)
        assertFalse(sessions.autoStopIfDue(id).value()) // calling again does nothing

        time.advanceMinutes(30)
        assertEquals(3_000L, sessions.finish(id).value().total.minor) // billed 60 min, not 105
    }

    @Test
    fun withoutAutoStopTheSessionKeepsRunningIntoOvertimeAndIsBilledForIt() = runBlocking {
        val id = sessions.start(station(), null, 60 * minute, false).value()
        time.advanceMinutes(90)
        assertFalse(sessions.autoStopIfDue(id).value())
        assertEquals(SessionStatus.RUNNING, sessions.get(id)!!.status)
        assertEquals(4_500L, sessions.finish(id).value().total.minor) // 90 min
    }

    @Test
    fun resumingAfterAnAutomaticStopIsBilledAsOvertimeAndDoesNotStopAgain() = runBlocking {
        val id = sessions.start(station(), null, 60 * minute, true).value()
        time.advanceMinutes(60)
        assertTrue(sessions.autoStopIfDue(id).value())
        sessions.resume(id).value()
        time.advanceMinutes(10)
        assertFalse(sessions.autoStopIfDue(id).value())
        assertEquals(SessionStatus.RUNNING, sessions.get(id)!!.status)
        assertEquals(3_500L, sessions.finish(id).value().total.minor) // 70 min
    }

    @Test
    fun aPausedOrFinishedSessionIsNeverAutoStopped() = runBlocking {
        val id = sessions.start(station(), null, 60 * minute, true).value()
        time.advanceMinutes(30)
        sessions.pause(id).value()
        time.advanceMinutes(120)
        assertFalse(sessions.autoStopIfDue(id).value())
        sessions.finish(id).value()
        assertFalse(sessions.autoStopIfDue(id).value())
    }

    @Test
    fun theAutomaticStopIsRecordedInThePauseHistoryAndTheAuditLog() = runBlocking {
        val id = sessions.start(station(), null, 60 * minute, true).value()
        val startedAt = time.wall
        time.advanceMinutes(75)
        sessions.autoStopIfDue(id).value()
        val pause = db.sessionDao().pausesOf(id).single()
        assertEquals(startedAt + 60 * minute, pause.pausedAtWall) // stamped at the planned end
        assertTrue(AuditAction.SESSION_AUTO_STOPPED in db.auditDao().all().map { it.action })
    }
}
