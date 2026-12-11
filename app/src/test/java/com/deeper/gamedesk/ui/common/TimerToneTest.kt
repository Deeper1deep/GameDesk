package com.deeper.gamedesk.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class TimerToneTest {

    private val minute = 60_000L

    @Test
    fun openEndedSessionNeverWarns() {
        assertEquals(TimerTone.NORMAL, timerTone(remainingMillis = null, paused = false))
        assertEquals(TimerTone.PAUSED, timerTone(remainingMillis = null, paused = true))
    }

    @Test
    fun plannedSessionTurnsAmberInTheLastFiveMinutes() {
        assertEquals(TimerTone.NORMAL, timerTone(30 * minute, paused = false))
        assertEquals(TimerTone.NORMAL, timerTone(5 * minute + 1, paused = false))
        assertEquals(TimerTone.WARNING, timerTone(5 * minute, paused = false))
        assertEquals(TimerTone.WARNING, timerTone(1, paused = false))
    }

    @Test
    fun finishedPlannedSessionIsDoneOrOvertime() {
        assertEquals(TimerTone.DONE, timerTone(0, paused = false))
        assertEquals(TimerTone.OVERTIME, timerTone(-1, paused = false))
        assertEquals(TimerTone.OVERTIME, timerTone(-10 * minute, paused = false))
    }

    @Test
    fun pausedPlannedSessionShowsPausedUnlessItIsOver() {
        assertEquals(TimerTone.PAUSED, timerTone(20 * minute, paused = true))
        assertEquals(TimerTone.PAUSED, timerTone(2 * minute, paused = true))
        assertEquals(TimerTone.DONE, timerTone(0, paused = true))
        assertEquals(TimerTone.DONE, timerTone(-5 * minute, paused = true))
    }

    @Test
    fun theWarningWindowIsFiveMinutes() {
        assertEquals(5 * minute, TIMER_WARNING_MILLIS)
    }
}
