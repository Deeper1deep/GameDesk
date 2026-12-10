package com.deeper.gamedesk.billing

import com.deeper.gamedesk.testutil.FakeTimeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannedTimeTest {

    private val minute = 60_000L

    @Test
    fun remainingTimeCountsDownAndGoesNegativeInOvertime() {
        assertEquals(40 * minute, PlannedTime.remainingMillis(60 * minute, 20 * minute))
        assertEquals(0L, PlannedTime.remainingMillis(60 * minute, 60 * minute))
        assertEquals(-5 * minute, PlannedTime.remainingMillis(60 * minute, 65 * minute))
    }

    @Test
    fun autoStopIsDueOnlyWhenArmedAndTheTimeIsReached() {
        assertFalse(PlannedTime.autoStopDue(60 * minute, true, 59 * minute))
        assertTrue(PlannedTime.autoStopDue(60 * minute, true, 60 * minute))
        assertTrue(PlannedTime.autoStopDue(60 * minute, true, 90 * minute))
        assertFalse(PlannedTime.autoStopDue(60 * minute, false, 90 * minute)) // not armed
        assertFalse(PlannedTime.autoStopDue(null, true, 90 * minute)) // open-ended session
    }

    @Test
    fun finishingCapsPlayTimeAtThePlannedEndOnlyWhenAutoStopIsArmed() {
        assertEquals(60 * minute, PlannedTime.cappedActiveMillis(60 * minute, true, 90 * minute))
        assertEquals(60 * minute, PlannedTime.cappedActiveMillis(60 * minute, true, 60 * minute))
        assertEquals(45 * minute, PlannedTime.cappedActiveMillis(60 * minute, true, 45 * minute))
        assertEquals(90 * minute, PlannedTime.cappedActiveMillis(60 * minute, false, 90 * minute)) // countdown only
        assertEquals(90 * minute, PlannedTime.cappedActiveMillis(null, true, 90 * minute)) // open-ended
    }

    @Test
    fun pauseAtPlannedEndCapsPlayTimeEvenWhenNoticedLate() {
        val time = FakeTimeSource()
        val running = SessionClock.start(time)
        time.advanceMinutes(75) // the app only notices 15 minutes after the planned end
        val stopped = PlannedTime.pauseAtPlannedEnd(running, time, 60 * minute)
        assertEquals(SessionStatus.PAUSED, stopped.status)
        assertEquals(60 * minute, stopped.accumulatedMillis)
        assertEquals(null, stopped.runningSince)
        time.advanceMinutes(30) // stays stopped, nothing more is counted
        assertEquals(60 * minute, SessionClock.activeMillis(stopped, time))
    }

    @Test
    fun pauseAtPlannedEndNeverAddsTimeThatDidNotHappen() {
        val time = FakeTimeSource()
        val running = SessionClock.start(time)
        time.advanceMinutes(10)
        val stopped = PlannedTime.pauseAtPlannedEnd(running, time, 60 * minute)
        assertEquals(10 * minute, stopped.accumulatedMillis) // min(actual, planned)
    }

    @Test
    fun onlyARunningSessionCanBeStoppedAndThePlanMustBePositive() {
        val time = FakeTimeSource()
        val paused = SessionClock.pause(SessionClock.start(time), time)
        assertThrows(IllegalStateException::class.java) {
            PlannedTime.pauseAtPlannedEnd(paused, time, 60 * minute)
        }
        val running = SessionClock.start(time)
        assertThrows(IllegalArgumentException::class.java) {
            PlannedTime.pauseAtPlannedEnd(running, time, 0L)
        }
    }
}
