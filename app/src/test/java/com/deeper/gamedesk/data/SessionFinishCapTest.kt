package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.testutil.FakeTimeSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for A4: a planned session never bills past its planned end — the
 * automatic stop pauses it there, and finishing bills at most the planned duration even
 * when the stop itself missed. Only a recorded extension moves the planned end.
 */
@RunWith(RobolectricTestRunner::class)
class SessionFinishCapTest {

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

    private suspend fun station(): Long =
        stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()

    @Test
    fun finishingARunningSessionWithAMissedAutoStopBillsOnlyThePlannedTime() = runBlocking {
        val id = station()
        // Planned 60 minutes; the app only finishes it 90 minutes in.
        val session = sessions.start(id, "أحمد", plannedMillis = 60 * 60_000L).value()
        time.advanceMinutes(90)
        val finished = sessions.finish(session).value()
        assertEquals(60 * 60_000L, finished.activeMillis) // capped at the planned end
        assertEquals(3_000L, finished.playCharge.minor) // 60 minutes at 30/hour
        assertEquals(3_000L, finished.total.minor)
    }

    @Test
    fun finishingAPausedSessionWithAMissedAutoStopBillsOnlyThePlannedTime() = runBlocking {
        val id = station()
        val session = sessions.start(id, "أحمد", plannedMillis = 60 * 60_000L).value()
        time.advanceMinutes(90)
        sessions.pause(session).value() // paused late, after the planned end
        val finished = sessions.finish(session).value()
        assertEquals(60 * 60_000L, finished.activeMillis)
        assertEquals(3_000L, finished.playCharge.minor)
    }

    @Test
    fun finishingAfterOverrunningWithoutExtendingBillsOnlyThePlannedTime() = runBlocking {
        val id = station()
        // Planned 60 minutes; the session runs 90 minutes with no extension recorded.
        val session = sessions.start(id, "أحمد", plannedMillis = 60 * 60_000L).value()
        time.advanceMinutes(90)
        val finished = sessions.finish(session).value()
        assertEquals(60 * 60_000L, finished.activeMillis) // the 30 overrun minutes add nothing
        assertEquals(3_000L, finished.playCharge.minor) // 60 minutes at 30/hour, not 90
        assertEquals(3_000L, finished.total.minor)
    }

    @Test
    fun resumingAfterAnAutoStopWithoutExtendingBillsOnlyThePlannedTime() = runBlocking {
        val id = station()
        val session = sessions.start(id, "أحمد", plannedMillis = 60 * 60_000L).value()
        time.advanceMinutes(75)
        assertTrue(sessions.autoStopIfDue(session).value()) // stops at the planned end
        sessions.resume(session).value() // the owner resumes without extending
        time.advanceMinutes(30) // 30 more minutes of play
        val finished = sessions.finish(session).value()
        assertEquals(60 * 60_000L, finished.activeMillis) // 60 planned + 0: no extension, no extra billing
        assertEquals(3_000L, finished.playCharge.minor)
    }

    @Test
    fun aSessionFinishedBeforeThePlannedEndIsBilledForItsRealTime() = runBlocking {
        val id = station()
        val session = sessions.start(id, "أحمد", plannedMillis = 60 * 60_000L).value()
        time.advanceMinutes(45)
        val finished = sessions.finish(session).value()
        assertEquals(45 * 60_000L, finished.activeMillis)
        assertEquals(Money(2_300), finished.playCharge) // 45 minutes at 30/hour = 22.50 -> 23
        assertEquals(2_300L, finished.total.minor)
    }
}
