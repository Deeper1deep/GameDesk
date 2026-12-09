package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.PaymentStatus
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.billing.SessionClock
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.db.clockState
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.FinishedSession
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PaymentRepository
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.testutil.FakeTimeSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Runs the real Room database in memory (via Robolectric) to prove the money and timer rules
 * hold at the database level, not only in pure functions.
 */
@RunWith(RobolectricTestRunner::class)
class SessionRepositoryTest {

    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var stations: StationRepository
    private lateinit var sessions: SessionRepository
    private lateinit var payments: PaymentRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, GameDeskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        time = FakeTimeSource()
        buildRepositories()
    }

    private fun buildRepositories() {
        val audit = AuditLogger(db.auditDao(), time)
        stations = StationRepository(db, time, audit)
        sessions = SessionRepository(db, time, audit)

        payments = PaymentRepository(db, time, audit)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun draft(
        number: Int = 1,
        rate: Long = 3_000L, // 30 pounds per hour
        status: StationStatus = StationStatus.AVAILABLE,
    ) = StationDraft(number, "جهاز $number", StationType.PS5, rate, null, null, status)

    private fun <T> Outcome<T>.value(): T {
        assertTrue("expected Ok but was $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }

    private fun Outcome<*>.failure(): FailReason {
        assertTrue("expected Fail but was $this", this is Outcome.Fail)
        return (this as Outcome.Fail).reason
    }

    private fun addStation(number: Int = 1, rate: Long = 3_000L): Long =
        runBlocking { stations.add(draft(number, rate)).value() }

    private fun finished(stationId: Long, minutes: Long, discount: Money = Money.ZERO): FinishedSession =
        runBlocking {
            val id = sessions.start(stationId, null).value()
            time.advanceMinutes(minutes)
            sessions.finish(id, discount).value()

        }

    @Test
    fun secondSessionOnTheSameStationIsRefused() = runBlocking {
        val station = addStation()
        sessions.start(station, null).value()
        assertEquals(FailReason.STATION_BUSY, sessions.start(station, null).failure())
        assertEquals(1, sessions.observeOpen().first().size)
    }

    @Test
    fun sessionsOnDifferentStationsRunTogether() = runBlocking {
        val a = addStation(1)
        val b = addStation(2)
        sessions.start(a, null).value()
        sessions.start(b, null).value()
        assertEquals(2, sessions.observeOpen().first().size)
    }

    @Test
    fun finishChargesPlayTimeAndFreesTheStation() = runBlocking {
        val station = addStation()
        val result = finished(station, 90)
        assertEquals(4_500L, result.total.minor) // 90 min at 30/h = 45
        assertNull(db.stationDao().get(station)!!.activeSessionId)
        assertTrue(sessions.start(station, null) is Outcome.Ok) // free again
    }

    @Test
    fun pausedTimeIsNotBilled() = runBlocking {
        val station = addStation()
        val id = sessions.start(station, null).value()

        time.advanceMinutes(20)
        sessions.pause(id).value()
        time.advanceMinutes(40) // paused
        sessions.resume(id).value()
        time.advanceMinutes(10)
        val result = sessions.finish(id).value()
        assertEquals(30 * 60_000L, result.activeMillis)
        assertEquals(1_500L, result.total.minor)
        assertEquals(1, db.sessionDao().pausesOf(id).size)
        assertTrue(db.sessionDao().pausesOf(id).all { it.resumedAtWall != null })
    }

    @Test
    fun repeatedTapsDoNotRepeatTheAction() = runBlocking {
        val station = addStation()
        val id = sessions.start(station, null).value()
        sessions.pause(id).value()
        assertEquals(FailReason.INVALID_STATE, sessions.pause(id).failure())
        sessions.resume(id).value()
        assertEquals(FailReason.INVALID_STATE, sessions.resume(id).failure())
        sessions.finish(id).value()
        assertEquals(FailReason.INVALID_STATE, sessions.finish(id).failure())
        assertEquals(1, db.sessionDao().pausesOf(id).size)
    }

    @Test
    fun priceChangeAfterStartDoesNotAffectTheRunningSession() = runBlocking {
        val station = addStation(rate = 3_000L)
        val id = sessions.start(station, null).value()
        stations.update(station, draft(rate = 5_000L)).value() // owner raises the price
        time.advanceMinutes(60)
        assertEquals(3_000L, sessions.finish(id).value().total.minor)

        // the next session uses the new price
        val second = sessions.start(station, null).value()
        time.advanceMinutes(60)
        assertEquals(5_000L, sessions.finish(second).value().total.minor)
    }

    @Test
    fun shopDefaultRoundingIsUsedWhenTheStationHasNone() = runBlocking {
        db.settingsDao().upsert(ShopSettings(roundingPolicy = RoundingPolicy.UP_60_MIN))
        val station = addStation(rate = 3_000L)
        assertEquals(3_000L, finished(station, 5).total.minor) // 5 min billed as a full hour
    }

    @Test
    fun defaultBillingRoundsToTheNearestMinute() = runBlocking {
        val station = addStation(rate = 3_000L)
        val id = sessions.start(station, null).value()
        time.advanceMillis(30 * 60_000L + 29_000L)
        assertEquals(1_500L, sessions.finish(id).value().total.minor) // 30:29 -> 30 min
    }

    @Test
    fun maintenanceStationCannotStartASession() = runBlocking {
        val id = stations.add(draft(status = StationStatus.MAINTENANCE)).value()
        assertEquals(FailReason.STATION_UNAVAILABLE, sessions.start(id, null).failure())
    }

    @Test
    fun stationWithAnOpenSessionCannotBeArchivedOrSentToMaintenance() = runBlocking {
        val station = addStation()
        sessions.start(station, null).value()
        assertEquals(FailReason.STATION_BUSY, stations.archive(station).failure())

        assertEquals(
            FailReason.STATION_BUSY,
            stations.update(station, draft(status = StationStatus.MAINTENANCE)).failure(),
        )
    }

    @Test
    fun archivingKeepsTheHistory() = runBlocking {
        val station = addStation()
        val result = finished(station, 30)
        stations.archive(station).value()
        assertEquals(0, stations.observeActive().first().size)
        assertEquals(result.total.minor, db.sessionDao().get(result.sessionId)!!.totalMinor)
    }

    @Test
    fun duplicateStationNumberIsRejected() = runBlocking {
        addStation(number = 1)
        assertEquals(FailReason.DUPLICATE_NUMBER, stations.add(draft(number = 1)).failure())
    }

    @Test
    fun partialPaymentLeavesADebtThatCanBeSettledLater() = runBlocking {
        val result = finished(addStation(), 90) // 45.00
        val first = payments.paySession(result.sessionId, Money.ofMajor(20), PaymentMethod.CASH, null, "k1").value()
        assertEquals(PaymentStatus.PARTIAL, first.status)
        assertEquals(2_500L, first.remaining.minor)

        val second = payments.paySession(result.sessionId, Money.ofMajor(25), PaymentMethod.WALLET, "tx-9", "k2").value()
        assertEquals(PaymentStatus.PAID, second.status)
        assertEquals(0L, second.remaining.minor)
    }


    @Test
    fun overpaymentIsReturnedAsChangeAndOnlyTheKeptPartIsRecorded() = runBlocking {
        val result = finished(addStation(), 60) // 30.00
        val settlement = payments.paySession(result.sessionId, Money.ofMajor(31), PaymentMethod.CASH, null, "k1").value()
        assertEquals(PaymentStatus.PAID, settlement.status)
        assertEquals(0L, settlement.remaining.minor)
        assertEquals(0L, settlement.change.minor) // the 1.00 change is handed back, not recorded
        val row = db.paymentDao().findByKey("k1")!!
        assertEquals(3_000L, row.amountMinor) // only what the shop kept
        assertEquals(0L, row.tipMinor)
        assertEquals(3_000L, db.paymentDao().paidForSession(result.sessionId))
        assertEquals(3_000L, payments.observeCollectedBetween(0L, Long.MAX_VALUE).first())
    }

    @Test
    fun overpaymentKeptAsTipClosesTheBillWithNoChange() = runBlocking {
        val result = finished(addStation(), 60) // 30.00
        val settlement = payments.paySession(result.sessionId, Money.ofMajor(35), PaymentMethod.CASH, null, "k1", tip = true).value()
        assertEquals(PaymentStatus.PAID, settlement.status)
        assertEquals(0L, settlement.remaining.minor)
        assertEquals(0L, settlement.change.minor) // the 5.00 extra is kept as a tip, not returned
        val row = db.paymentDao().findByKey("k1")!!
        assertEquals(3_500L, row.amountMinor) // all the money that stayed in the drawer
        assertEquals(500L, row.tipMinor)
        assertEquals(3_000L, db.paymentDao().paidForSession(result.sessionId)) // the tip does not pay the bill
    }

    @Test
    fun tipBelowTheBillKeepsTheRestAsDebt() = runBlocking {
        val result = finished(addStation(), 60) // 30.00
        val settlement = payments.paySession(result.sessionId, Money.ofMajor(20), PaymentMethod.CASH, null, "k1", tip = true).value()
        assertEquals(PaymentStatus.PARTIAL, settlement.status)
        assertEquals(1_000L, settlement.remaining.minor)
        assertEquals(0L, db.paymentDao().findByKey("k1")!!.tipMinor) // nothing above the bill, so no tip
    }

    @Test
    fun theSamePaymentKeyIsRecordedOnlyOnce() = runBlocking {
        val result = finished(addStation(), 60) // 30.00
        repeat(3) {
            payments.paySession(result.sessionId, Money.ofMajor(10), PaymentMethod.CASH, null, "same-key").value()
        }
        assertEquals(1, db.paymentDao().countForSession(result.sessionId))
        assertEquals(1_000L, db.paymentDao().paidForSession(result.sessionId))
    }

    @Test
    fun unfinishedSessionsCannotBePaid() = runBlocking {
        val id = sessions.start(addStation(), null).value()
        val outcome = payments.paySession(id, Money.ofMajor(5), PaymentMethod.CASH, null, "k1")
        assertEquals(FailReason.INVALID_STATE, outcome.failure())
    }

    @Test
    fun anUnpaidSessionIsFullDebtNotCollectedMoney() = runBlocking {
        val result = finished(addStation(), 60)
        val settlement = payments.settlementOfSession(result.sessionId).value()
        assertEquals(PaymentStatus.UNPAID, settlement.status)
        assertEquals(3_000L, settlement.remaining.minor)

        val collected = payments.observeCollectedBetween(0L, Long.MAX_VALUE).first()
        assertEquals(0L, collected)
    }

    @Test
    fun discountReducesTheBillAndIsAudited() = runBlocking {
        val result = finished(addStation(), 90, discount = Money.ofMajor(5))
        assertEquals(4_000L, result.total.minor)
        val actions = db.auditDao().all().map { it.action }
        assertTrue(AuditAction.DISCOUNT_APPLIED in actions)
        assertTrue(AuditAction.SESSION_FINISHED in actions)
    }

    @Test
    fun aDiscountLargerThanTheBillIsRejectedAndTheSessionStaysOpen() = runBlocking {
        val station = addStation()
        val id = sessions.start(station, null).value()
        time.advanceMinutes(60)
        assertEquals(FailReason.INVALID_INPUT, sessions.finish(id, Money.ofMajor(31)).failure())
        assertEquals(SessionStatus.RUNNING, sessions.get(id)!!.status)
        assertEquals(id, db.stationDao().get(station)!!.activeSessionId)
    }

    @Test
    fun pricingChangesAreAudited() = runBlocking {
        val station = addStation(rate = 3_000L)
        stations.update(station, draft(rate = 4_000L)).value()
        assertTrue(AuditAction.PRICING_CHANGED in db.auditDao().all().map { it.action })
    }

    @Test
    fun aRunningSessionSurvivesTheAppBeingRecreated() = runBlocking {

        val station = addStation()
        val id = sessions.start(station, "أحمد").value()
        time.advanceMinutes(20)

        // The process dies; a new one opens the same database with fresh repositories.
        buildRepositories()
        val restored = sessions.get(id)!!
        assertEquals(SessionStatus.RUNNING, restored.status)
        assertEquals("أحمد", restored.customerName)
        assertEquals(20 * 60_000L, SessionClock.activeMillis(restored.clockState(), time))

        time.advanceMinutes(10)
        assertEquals(1_500L, sessions.finish(id).value().total.minor)
    }

    @Test
    fun aSessionRunningThroughARebootKeepsCountingByTheWallClock() = runBlocking {
        val station = addStation()
        val id = sessions.start(station, null).value()
        time.advanceMinutes(10)
        // phone restarts and stays off for 15 minutes
        time.wall += 15 * 60_000L
        time.elapsed = 1_000L
        time.boot += 1
        buildRepositories()
        assertEquals(25 * 60_000L, sessions.finish(id).value().activeMillis)
    }

    @Test
    fun aSessionCrossingMidnightIsRevenueOfTheDayItEnds() = runBlocking {
        val zoneStart = java.time.ZonedDateTime.of(2026, 3, 10, 23, 30, 0, 0, java.time.ZoneId.of("Africa/Cairo"))
        time.wall = zoneStart.toInstant().toEpochMilli()

        val station = addStation()
        val result = finished(station, 75) // ends 00:45 on the 11th
        val zone = java.time.ZoneId.of("Africa/Cairo")
        val day10 = com.deeper.gamedesk.billing.BusinessDay.startOf(java.time.LocalDate.of(2026, 3, 10), zone)
        val day11 = com.deeper.gamedesk.billing.BusinessDay.startOf(java.time.LocalDate.of(2026, 3, 11), zone)
        val day12 = com.deeper.gamedesk.billing.BusinessDay.startOf(java.time.LocalDate.of(2026, 3, 12), zone)
        assertEquals(0L, sessions.observeRevenueBetween(day10, day11).first())
        assertEquals(result.total.minor, sessions.observeRevenueBetween(day11, day12).first())
    }
}
