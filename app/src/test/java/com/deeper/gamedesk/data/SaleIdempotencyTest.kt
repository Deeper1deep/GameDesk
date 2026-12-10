package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.ProductRepository
import com.deeper.gamedesk.data.repo.SaleLine
import com.deeper.gamedesk.data.repo.SalePaymentInput
import com.deeper.gamedesk.data.repo.SalesRepository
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
 * The sale's own idempotency key (v6: `sales.idempotencyKey`). A sale made without a
 * payment used to record no key anywhere, so sending it twice created two sales and
 * took stock twice (see FinancialSuspectsTest S1); the key closes that hole for
 * callers that pass one. A sale without any key still cannot be deduplicated — that
 * is the caller's responsibility, not the database's.
 */
@RunWith(RobolectricTestRunner::class)
class SaleIdempotencyTest {

    private lateinit var db: GameDeskDatabase
    private lateinit var products: ProductRepository
    private lateinit var sales: SalesRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, GameDeskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val time = FakeTimeSource()
        val audit = AuditLogger(db.auditDao(), time)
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

    private suspend fun product(stock: Int = 10, track: Boolean = true): Long =
        products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, stock, 0, track)).value()

    @Test
    fun sellingTheSameSaleTwiceWithTheSameKeyCreatesOneSale() = runBlocking {
        val a = product(stock = 10)
        val lines = listOf(SaleLine(a, 2))

        val first = sales.sell(lines, null, idempotencyKey = "sale-1").value()
        val second = sales.sell(lines, null, idempotencyKey = "sale-1").value()

        assertEquals(first.saleId, second.saleId)
        assertEquals(1, db.saleDao().itemsOf(first.saleId).size)
        assertEquals(8, db.productDao().get(a)!!.stockQty) // stock taken once, not twice
    }

    @Test
    fun sellingTheSameSaleTwiceWithTheSamePaymentKeyCreatesOneSale() = runBlocking {
        val a = product(stock = 10)
        val lines = listOf(SaleLine(a, 2))
        val payment = SalePaymentInput(Money(2_000L), PaymentMethod.CASH, null, "pay-1")

        val first = sales.sell(lines, null, payment = payment).value()
        val second = sales.sell(lines, null, payment = payment).value()

        assertEquals(first.saleId, second.saleId)
        assertEquals(1, db.paymentDao().activeForSale(first.saleId).size)
        assertEquals(8, db.productDao().get(a)!!.stockQty)
    }

    @Test
    fun replayingAKeyOfAVoidedSaleIsRejected() = runBlocking {
        val a = product(stock = 10)
        val sale = sales.sell(listOf(SaleLine(a, 2)), null, idempotencyKey = "sale-1").value()
        sales.voidSale(sale.saleId).value()

        assertEquals(
            FailReason.INVALID_INPUT,
            sales.sell(listOf(SaleLine(a, 2)), null, idempotencyKey = "sale-1").failure(),
        )
        assertEquals(10, db.productDao().get(a)!!.stockQty) // the void restocked; no second sale
    }

    @Test
    fun sellingWithoutAKeyStillCreatesSeparateSales() = runBlocking {
        // No key, no deduplication: the caller must supply the key for a retry to be safe.
        val a = product(stock = 10)
        val lines = listOf(SaleLine(a, 2))
        sales.sell(lines, null).value()
        sales.sell(lines, null).value()

        assertEquals(2, sales.observeSalesBetween(0L, Long.MAX_VALUE).first().size)
    }

    @Test
    fun aBlankSaleKeyIsRejected() = runBlocking {
        val a = product(stock = 10)
        assertEquals(
            FailReason.INVALID_INPUT,
            sales.sell(listOf(SaleLine(a, 1)), null, idempotencyKey = "  ").failure(),
        )
    }

    @Test
    fun theSaleKeyAndTheStockTakenAreStoredOnTheSaleRows() = runBlocking {
        val tracked = product(stock = 10, track = true)
        val untracked = products.add(
            ProductDraft("شيبسي", "مشروبات", 500L, null, 20, 0, false),
        ).value()
        val sale = sales.sell(
            listOf(SaleLine(tracked, 2), SaleLine(untracked, 3)),
            null,
            idempotencyKey = "sale-9",
        ).value()

        assertEquals("sale-9", db.saleDao().get(sale.saleId)!!.idempotencyKey)
        val items = db.saleDao().itemsOf(sale.saleId).associateBy { it.productId }
        assertEquals(2, items[tracked]!!.stockTakenQty)
        assertEquals(0, items[untracked]!!.stockTakenQty)
    }
}
