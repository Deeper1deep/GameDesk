package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PaymentRepository
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.ProductRepository
import com.deeper.gamedesk.data.repo.ReportRepository
import com.deeper.gamedesk.data.repo.SaleLine
import com.deeper.gamedesk.data.repo.SalePaymentInput
import com.deeper.gamedesk.data.repo.SalesRepository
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
 * Regression tests for the Phase 1 financial fixes in the payment flow: A1 (no zero-amount
 * payment on a fully paid session), A2 (idempotency keys scoped to the payment they created)
 * and A6 (voiding a session payment).
 */
@RunWith(RobolectricTestRunner::class)
class PaymentFixesTest {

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

    private fun Outcome<*>.failure(): FailReason {
        assertTrue("expected Fail but was $this", this is Outcome.Fail)
        return (this as Outcome.Fail).reason
    }

    /** A finished 60-minute session at 30/hour: total 3,000 minor, no items, no discount. */
    private suspend fun finishedSession(): Long {
        val station = stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()
        val session = sessions.start(station, "أحمد").value()
        time.advanceMinutes(60)
        sessions.finish(session).value()
        return session
    }

    private suspend fun paidCount(sessionId: Long): Int = db.paymentDao().countForSession(sessionId)

    private suspend fun actions(): List<String> = db.auditDao().all().map { it.action }

    // ---- A1: paying a fully paid session ----------------------------------------------

    @Test
    fun payingAFullyPaidSessionRecordsNothing() = runBlocking {
        val session = finishedSession()
        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()

        val again = payments.paySession(session, Money(1_000), PaymentMethod.CASH, null, "pay-2").value()
        assertEquals(3_000L, again.paid.minor) // still just the first payment
        assertEquals(0L, again.remaining.minor)

        assertEquals(1, paidCount(session)) // no zero-amount row
        assertNull(db.paymentDao().findByKey("pay-2")) // the key was not consumed
        assertEquals(1, actions().count { it == AuditAction.PAYMENT_ADDED }) // no zero-amount audit event
    }

    @Test
    fun payingAFullyPaidSessionWithTipRecordsOnlyTheTip() = runBlocking {
        val session = finishedSession()
        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()

        // The whole amount is excess, so with the tip choice it is all kept as a tip.
        val again = payments.paySession(session, Money(500), PaymentMethod.CASH, null, "pay-2", tip = true).value()
        assertEquals(3_000L, again.paid.minor) // the tip never pays the bill
        assertEquals(0L, again.remaining.minor)

        assertEquals(2, paidCount(session))
        val tipPayment = db.paymentDao().findByKey("pay-2")!!
        assertEquals(500L, tipPayment.amountMinor)
        assertEquals(500L, tipPayment.tipMinor)
    }

    // ---- A2: idempotency keys are scoped to their payment ------------------------------

    @Test
    fun aSessionPaymentKeyCannotCreateASale() = runBlocking {
        val session = finishedSession()
        payments.paySession(session, Money(1_000), PaymentMethod.CASH, null, "shared-key").value()
        val product = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)).value()

        val outcome = sales.sell(
            listOf(SaleLine(product, 1)),
            null,
            payment = SalePaymentInput(Money(1_000), PaymentMethod.CASH, null, "shared-key"),
        )
        assertEquals(FailReason.INVALID_INPUT, outcome.failure())
        assertTrue(db.saleDao().observeBetween(0L, Long.MAX_VALUE).first().isEmpty()) // no sale created
        assertEquals(10, db.productDao().get(product)!!.stockQty) // and no stock was taken
        assertNull(db.paymentDao().findByKey("shared-key")!!.saleId) // the key still belongs to the session
    }

    @Test
    fun aSalePaymentKeyCannotPayASession() = runBlocking {
        val product = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)).value()
        sales.sell(
            listOf(SaleLine(product, 1)),
            null,
            payment = SalePaymentInput(Money(1_000), PaymentMethod.CASH, null, "sale-key"),
        ).value()
        val session = finishedSession()

        val outcome = payments.paySession(session, Money(1_000), PaymentMethod.CASH, null, "sale-key")
        assertEquals(FailReason.INVALID_INPUT, outcome.failure())
        assertEquals(0L, payments.settlementOfSession(session).value().paid.minor)
        assertEquals(0, paidCount(session))
    }

    @Test
    fun aSalePaymentKeyCannotPayAnotherSale() = runBlocking {
        val product = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)).value()
        sales.sell(
            listOf(SaleLine(product, 1)),
            null,
            payment = SalePaymentInput(Money(1_000), PaymentMethod.CASH, null, "sale-key"),
        ).value()
        val second = sales.sell(listOf(SaleLine(product, 1)), null).value()

        val outcome = sales.paySale(second.saleId, Money(1_000), PaymentMethod.CASH, null, "sale-key")
        assertEquals(FailReason.INVALID_INPUT, outcome.failure())
        assertEquals(0L, db.paymentDao().paidForSale(second.saleId)) // still unpaid
        assertEquals(0, db.paymentDao().countForSale(second.saleId))
    }

    @Test
    fun replayingAPaymentKeyOnTheSameSessionReturnsTheSameSettlement() = runBlocking {
        val session = finishedSession()
        payments.paySession(session, Money(1_000), PaymentMethod.CASH, null, "pay-1").value()

        val replay = payments.paySession(session, Money(2_000), PaymentMethod.CASH, null, "pay-1").value()
        assertEquals(1_000L, replay.paid.minor)
        assertEquals(2_000L, replay.remaining.minor)
        assertEquals(1, paidCount(session)) // no second row
    }

    @Test
    fun aVoidedPaymentKeyCannotBeReused() = runBlocking {
        val session = finishedSession()
        payments.paySession(session, Money(1_000), PaymentMethod.CASH, null, "pay-1").value()
        payments.voidSessionPayment(db.paymentDao().findByKey("pay-1")!!.id).value()

        val outcome = payments.paySession(session, Money(1_000), PaymentMethod.CASH, null, "pay-1")
        assertEquals(FailReason.INVALID_INPUT, outcome.failure())
        assertEquals(0, paidCount(session)) // still voided; nothing recorded again
    }

    @Test
    fun replayingASaleKeyAfterTheSaleWasVoidedIsRefused() = runBlocking {
        val product = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)).value()
        val payment = SalePaymentInput(Money(1_000), PaymentMethod.CASH, null, "sale-key")
        val sale = sales.sell(listOf(SaleLine(product, 1)), null, payment = payment).value()
        sales.voidSale(sale.saleId).value()

        val outcome = sales.sell(
            listOf(SaleLine(product, 1)),
            null,
            payment = payment,
        )
        assertEquals(FailReason.INVALID_INPUT, outcome.failure())
    }

    // ---- A6: voiding a session payment -------------------------------------------------

    @Test
    fun voidingASessionPaymentRestoresTheDebtAndExcludesItEverywhere() = runBlocking {
        val session = finishedSession()
        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()
        val paymentId = db.paymentDao().findByKey("pay-1")!!.id

        payments.voidSessionPayment(paymentId).value()

        val settlement = payments.settlementOfSession(session).value()
        assertEquals(0L, settlement.paid.minor)
        assertEquals(3_000L, settlement.remaining.minor)
        val debts = reports.debts().value()
        assertEquals(1, debts.size)
        assertEquals(0L, debts.single().paidMinor)
        assertEquals(3_000L, debts.single().totalMinor)
        assertTrue(AuditAction.PAYMENT_VOIDED in actions())
    }

    @Test
    fun voidingASessionPaymentTwiceIsRefused() = runBlocking {
        val session = finishedSession()
        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()
        val paymentId = db.paymentDao().findByKey("pay-1")!!.id

        payments.voidSessionPayment(paymentId).value()
        assertEquals(FailReason.INVALID_STATE, payments.voidSessionPayment(paymentId).failure())
    }

    @Test
    fun voidingASalePaymentAsASessionPaymentIsRefused() = runBlocking {
        val product = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 10, 0, true)).value()
        val sale = sales.sell(
            listOf(SaleLine(product, 1)),
            null,
            payment = SalePaymentInput(Money(1_000), PaymentMethod.CASH, null, "sale-key"),
        ).value()
        val paymentId = db.paymentDao().findByKey("sale-key")!!.id

        assertEquals(FailReason.INVALID_STATE, payments.voidSessionPayment(paymentId).failure())
        assertEquals(1_000L, db.paymentDao().paidForSale(sale.saleId)) // untouched
    }

    @Test
    fun voidingAnUnknownPaymentIsNotFound() = runBlocking {
        assertEquals(FailReason.NOT_FOUND, payments.voidSessionPayment(999_999L).failure())
    }
}
