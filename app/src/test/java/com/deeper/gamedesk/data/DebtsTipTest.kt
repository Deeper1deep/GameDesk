package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PaymentRepository
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.ProductRepository
import com.deeper.gamedesk.data.repo.ReportRepository
import com.deeper.gamedesk.data.repo.SalesRepository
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
 * Regression test for A3: the debts list must count a tip the same way every other figure
 * does — a tip never pays the bill, so the bill-applied part of a payment is amount - tip.
 */
@RunWith(RobolectricTestRunner::class)
class DebtsTipTest {

    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var stations: StationRepository
    private lateinit var sessions: SessionRepository
    private lateinit var payments: PaymentRepository
    private lateinit var products: ProductRepository
    private lateinit var sales: SalesRepository
    private lateinit var reports: ReportRepository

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
        payments = PaymentRepository(db, time, audit)
        products = ProductRepository(db, audit)
        sales = SalesRepository(db, time, audit)
        reports = ReportRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun <T> Outcome<T>.value(): T {
        assertTrue("expected Ok but was $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }

    @Test
    fun aTipDoesNotReduceTheDebtInTheDebtsList() = runBlocking {
        val station = stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()
        val pepsi = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 20, 0, true)).value()
        val session = sessions.start(station, "أحمد").value()
        sales.addToSession(session, pepsi, 2).value()
        time.advanceMinutes(60)
        sessions.finish(session, Money(500)).value() // 45.00 bill: 30 play + 20 items - 5 discount
        // Pay 30.00 cash, then settle the 15.00 debt with 20.00 and leave the 5.00 as a tip.
        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()
        payments.paySession(session, Money(2_000), PaymentMethod.CASH, null, "pay-2", tip = true).value()

        val settlement = payments.settlementOfSession(session).value()
        assertEquals(0L, settlement.remaining.minor) // fully paid: 30 + 15 applied

        val debts = reports.debts().value()
        assertTrue(debts.isEmpty()) // nothing owed: the tip never counted as bill payment
    }

    @Test
    fun aTipDoesNotHideAPartialDebtInTheDebtsList() = runBlocking {
        // A tip only arises as the excess over the remaining bill, so it settles the bill —
        // until an earlier payment is voided. Then the tipped payment is all that is left,
        // and the debt must still be counted net of the tip.
        val station = stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()
        val pepsi = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 20, 0, true)).value()
        val session = sessions.start(station, "أحمد").value()
        sales.addToSession(session, pepsi, 2).value()
        time.advanceMinutes(60)
        sessions.finish(session, Money(500)).value() // 45.00 bill
        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()
        payments.paySession(session, Money(2_000), PaymentMethod.CASH, null, "pay-2", tip = true).value()
        payments.voidSessionPayment(db.paymentDao().findByKey("pay-1")!!.id).value()

        assertEquals(1_500L, db.paymentDao().paidForSession(session)) // only the tipped payment is left
        val debts = reports.debts().value()
        assertEquals(1, debts.size)
        assertEquals(4_500L, debts.single().totalMinor)
        assertEquals(1_500L, debts.single().paidMinor) // 20.00 handed - 5.00 tip, not 20.00
        assertEquals(3_000L, debts.single().totalMinor - debts.single().paidMinor)
    }
}
