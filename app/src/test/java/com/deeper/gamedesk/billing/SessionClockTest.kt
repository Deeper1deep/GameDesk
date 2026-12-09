package com.deeper.gamedesk.billing

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionClockTest {

    private val minute = 60_000L

    private class FakeTime(
        var wall: Long = 1_700_000_000_000L,
        var elapsed: Long = 5_000_000L,
        var boot: Long = 1L,
    ) : TimeSource {
        override fun wallMillis() = wall
        override fun elapsedMillis() = elapsed
        override fun bootId() = boot

        /** Time passes normally on both clocks. */
        fun advance(ms: Long) {
            wall += ms
            elapsed += ms
        }

        /** The phone restarts: monotonic clock restarts, boot id changes. Wall time keeps going. */
        fun reboot(offMillis: Long) {
            wall += offMillis

            elapsed = 1_000L
            boot += 1
        }
    }

    @Test
    fun runningSessionCountsTime() {
        val t = FakeTime()
        val s = SessionClock.start(t)
        t.advance(30 * minute)
        assertEquals(30 * minute, SessionClock.activeMillis(s, t))
    }

    @Test
    fun pausedTimeIsNotCounted() {
        val t = FakeTime()
        var s = SessionClock.start(t)
        t.advance(20 * minute)
        s = SessionClock.pause(s, t)
        t.advance(40 * minute) // paused: must not count
        assertEquals(20 * minute, SessionClock.activeMillis(s, t))
        s = SessionClock.resume(s, t)
        t.advance(10 * minute)
        s = SessionClock.finish(s, t)
        assertEquals(30 * minute, s.accumulatedMillis)
        assertEquals(SessionStatus.COMPLETED, s.status)
        assertNull(s.runningSince)
    }

    @Test
    fun changingThePhoneClockDuringARunDoesNotChangeTheBill() {
        val t = FakeTime()

        val s = SessionClock.start(t)
        t.elapsed += 10 * minute
        t.wall -= 3 * 60 * minute // user sets the clock back 3 hours
        assertEquals(10 * minute, SessionClock.activeMillis(s, t))
        t.wall += 5 * 60 * minute // ...or forward
        assertEquals(10 * minute, SessionClock.activeMillis(s, t))
    }

    @Test
    fun closingAndReopeningTheAppKeepsTheTime() {
        val t = FakeTime()
        val started = SessionClock.start(t)
        // Simulate the database round trip: the state is only plain stored values.
        val stored = started.copy()
        t.advance(25 * minute) // app was closed meanwhile; same boot, clocks kept running
        assertEquals(25 * minute, SessionClock.activeMillis(stored, t))
    }

    @Test
    fun rebootWhileRunningFallsBackToTheWallClock() {
        val t = FakeTime()
        val s = SessionClock.start(t)
        t.advance(10 * minute)
        t.reboot(offMillis = 15 * minute) // phone was off 15 min
        assertEquals(25 * minute, SessionClock.activeMillis(s, t))
    }

    @Test
    fun rebootWhilePausedAddsNothing() {
        val t = FakeTime()
        var s = SessionClock.start(t)
        t.advance(12 * minute)

        s = SessionClock.pause(s, t)
        t.reboot(offMillis = 3 * 60 * minute)
        assertEquals(12 * minute, SessionClock.activeMillis(s, t))
        s = SessionClock.resume(s, t)
        t.advance(8 * minute)
        assertEquals(20 * minute, SessionClock.activeMillis(s, t))
    }

    @Test
    fun wallClockGoingBackwardsAfterRebootNeverGivesNegativeTime() {
        val t = FakeTime()
        val s = SessionClock.start(t)
        t.reboot(offMillis = -2 * 60 * minute)
        assertEquals(0L, SessionClock.activeMillis(s, t))
    }

    @Test
    fun sessionCrossingMidnightIsMeasuredAndPricedCorrectly() {
        val zone = ZoneId.of("Africa/Cairo")
        val start = ZonedDateTime.of(2026, 3, 10, 23, 30, 0, 0, zone).toInstant().toEpochMilli()
        val t = FakeTime(wall = start)
        var s = SessionClock.start(t)
        t.advance(75 * minute) // ends 00:45 on the 11th
        s = SessionClock.finish(s, t)

        assertEquals(75 * minute, s.accumulatedMillis)
        val price = BillingEngine.sessionCharge(s.accumulatedMillis, PricingConfig(Money.ofMajor(30)))
        assertEquals(3_800L, price.minor) // 75 min at 30/h = 37.50 -> 38

        // Revenue belongs to the day the session ended.
        assertEquals(10, BusinessDay.dateOf(s.startedAtWallMillis, zone).dayOfMonth)
        assertEquals(11, BusinessDay.revenueDate(s.endedAtWallMillis!!, zone).dayOfMonth)

    }

    @Test
    fun invalidTransitionsAreRejected() {
        val t = FakeTime()
        val running = SessionClock.start(t)
        val paused = SessionClock.pause(running, t)
        val done = SessionClock.finish(running, t)

        assertThrows(IllegalStateException::class.java) { SessionClock.pause(paused, t) }
        assertThrows(IllegalStateException::class.java) { SessionClock.resume(running, t) }
        assertThrows(IllegalStateException::class.java) { SessionClock.finish(done, t) }
        assertThrows(IllegalStateException::class.java) { SessionClock.pause(done, t) }
    }

    @Test
    fun aPausedSessionCanBeFinishedDirectly() {
        val t = FakeTime()
        var s = SessionClock.start(t)
        t.advance(5 * minute)
        s = SessionClock.pause(s, t)
        t.advance(60 * minute)
        s = SessionClock.finish(s, t)
        assertEquals(5 * minute, s.accumulatedMillis)
        assertTrue(s.endedAtWallMillis!! >= s.startedAtWallMillis)
    }
}
