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
import com.deeper.gamedesk.data.repo.CustomerDraft
import com.deeper.gamedesk.data.repo.CustomerRepository
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PaymentRepository
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.ProductRepository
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Loyalty earning through the real payment paths: a customer's payments earn one
 * point per whole pound of the bill-applied amount, tips never earn, and voiding
 * a payment takes its points back (clamped at zero when they were already spent).
 * In-memory Room + [FakeTimeSource], the same harness as [BackupRepositoryTest].
 */
@RunWith(RobolectricTestRunner::class)
class LoyaltyEarningTest {

    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var customers: CustomerRepository
    private lateinit var stations: StationRepository
    private lateinit var sessions: SessionRepository
    private lateinit var payments: PaymentRepository
    private lateinit var products: ProductRepository
    private lateinit var sales: SalesRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, GameDeskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        time = FakeTimeSource()
        val audit = AuditLogger(db.auditDao(), time)
        customers = CustomerRepository(db, time, audit)
        stations = StationRepository(db, time, audit)
        sessions = SessionRepository(db, time, audit)
        payments = PaymentRepository(db, time, audit)
        products = ProductRepository(db, audit)
        sales = SalesRepository(db, time, audit)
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

    private suspend fun addCustomer(name: String = "أحمد"): Long =
        customers.add(CustomerDraft(name, null, null)).value()

    private suspend fun addStation(): Long =
        stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()

    private suspend fun addProduct(): Long =
        products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 20, 0, true)).value()

    /** A finished 60-minute session at 3000/hour: total 3000 minor, nothing paid yet. */
    private suspend fun finishedSession(stationId: Long, customerId: Long?): Long {
        val session = sessions.start(stationId, "أحمد", customerId = customerId).value()
        time.advanceMinutes(60)
        sessions.finish(session, Money.ZERO).value()
        return session
    }

    private suspend fun pointsOf(customerId: Long): Int? = customers.get(customerId)?.points

    @Test
    fun paySession_awardsPointsOnTheBillAppliedAmount() = runBlocking {
        val customer = addCustomer()
        val session = finishedSession(addStation(), customer)

        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()

        assertEquals(30, pointsOf(customer))
    }

    @Test
    fun paySession_tipDoesNotEarnExtraPoints() = runBlocking {
        val customer = addCustomer()
        val session = finishedSession(addStation(), customer)

        // 3500 handed on a 3000 bill, change kept as a tip: only the 3000 bill part earns.
        payments.paySession(session, Money(3_500), PaymentMethod.CASH, null, "pay-1", tip = true).value()

        assertEquals(30, pointsOf(customer))
    }

    @Test
    fun paySession_partialPaymentAwardsOnlyOnThePartPaid() = runBlocking {
        val customer = addCustomer()
        val session = finishedSession(addStation(), customer)

        payments.paySession(session, Money(1_500), PaymentMethod.CASH, null, "pay-1").value()

        assertEquals(15, pointsOf(customer))
    }

    @Test
    fun paySale_awardsPoints() = runBlocking {
        val customer = addCustomer()
        val pepsi = addProduct()
        val sale = sales.sell(listOf(SaleLine(pepsi, 1)), null, customerId = customer).value().saleId

        sales.paySale(sale, Money(1_000), PaymentMethod.CASH, null, "pay-sale-1").value()

        assertEquals(10, pointsOf(customer))
    }

    @Test
    fun sell_withPaymentAwardsPoints() = runBlocking {
        val customer = addCustomer()
        val pepsi = addProduct()

        sales.sell(
            listOf(SaleLine(pepsi, 1)),
            null,
            payment = SalePaymentInput(Money(1_000), PaymentMethod.CASH, null, "sale-pay-1"),
            customerId = customer,
        ).value()

        assertEquals(10, pointsOf(customer))
    }

    @Test
    fun voidSessionPayment_revokesThePoints() = runBlocking {
        val customer = addCustomer()
        val session = finishedSession(addStation(), customer)
        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()
        assertEquals(30, pointsOf(customer))

        val paymentId = payments.paymentsForSession(session).first().id
        payments.voidSessionPayment(paymentId).value()

        assertEquals(0, pointsOf(customer))
    }

    @Test
    fun voidSale_revokesThePoints() = runBlocking {
        val customer = addCustomer()
        val pepsi = addProduct()
        val sale = sales.sell(
            listOf(SaleLine(pepsi, 1)),
            null,
            payment = SalePaymentInput(Money(1_000), PaymentMethod.CASH, null, "sale-pay-1"),
            customerId = customer,
        ).value().saleId
        assertEquals(10, pointsOf(customer))

        sales.voidSale(sale).value()

        assertEquals(0, pointsOf(customer))
    }

    @Test
    fun paymentWithoutCustomerAwardsNothing() = runBlocking {
        val session = finishedSession(addStation(), null)
        payments.paySession(session, Money(3_000), PaymentMethod.CASH, null, "pay-1").value()

        // No customer record exists at all, so no points exist anywhere.
        assertTrue(db.customerDao().observeActive().first().isEmpty())
    }

    @Test
    fun unknownOrArchivedCustomerIsRefusedAtSessionStartAndSaleCreation() = runBlocking {
        val station = addStation()
        val pepsi = addProduct()

        assertEquals(FailReason.NOT_FOUND, sessions.start(station, "أحمد", customerId = 999).failure())
        assertEquals(
            FailReason.NOT_FOUND,
            sales.sell(listOf(SaleLine(pepsi, 1)), null, customerId = 999).failure(),
        )

        val customer = addCustomer()
        customers.archive(customer).value()
        assertEquals(FailReason.NOT_FOUND, sessions.start(station, "أحمد", customerId = customer).failure())
        assertEquals(
            FailReason.NOT_FOUND,
            sales.sell(listOf(SaleLine(pepsi, 1)), null, customerId = customer).failure(),
        )
    }
}
