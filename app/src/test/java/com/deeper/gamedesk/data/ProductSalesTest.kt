package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.PaymentStatus
import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.ExpenseDraft
import com.deeper.gamedesk.data.repo.ExpenseRepository
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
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

/** Products, stock, product lines on sessions, stand-alone sales and expenses, on real Room. */
@RunWith(RobolectricTestRunner::class)
class ProductSalesTest {

    private val minute = 60_000L
    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var stations: StationRepository
    private lateinit var sessions: SessionRepository
    private lateinit var products: ProductRepository
    private lateinit var sales: SalesRepository
    private lateinit var expenses: ExpenseRepository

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
        products = ProductRepository(db, audit)
        sales = SalesRepository(db, time, audit)
        expenses = ExpenseRepository(db, time, audit)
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

    private fun draft(
        name: String = "بيبسي",
        price: Long = 1_000L,
        stock: Int = 10,
        track: Boolean = true,
        low: Int = 0,
    ) = ProductDraft(name, "مشروبات", price, null, stock, low, track)

    private suspend fun product(
        name: String = "بيبسي",
        price: Long = 1_000L,
        stock: Int = 10,
        track: Boolean = true,
        low: Int = 0,
    ): Long = products.add(draft(name, price, stock, track, low)).value()

    private suspend fun stockOf(productId: Long): Int = db.productDao().get(productId)!!.stockQty

    private suspend fun runningSession(): Long {
        val station = stations.add(
            StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE),
        ).value()
        return sessions.start(station, null).value()
    }

    private suspend fun actions(): List<String> = db.auditDao().all().map { it.action }

    // ---- product lines on a session -------------------------------------------------------

    @Test
    fun addingToASessionTakesFromStock() = runBlocking {
        val p = product(stock = 10)
        sales.addToSession(runningSession(), p, 3).value()
        assertEquals(7, stockOf(p))
    }

    @Test
    fun cannotSellMoreThanStock() = runBlocking {
        val p = product(stock = 2)
        val session = runningSession()
        assertEquals(FailReason.INSUFFICIENT_STOCK, sales.addToSession(session, p, 3).failure())
        assertEquals(2, stockOf(p))
        assertEquals(0, db.sessionItemDao().listFor(session).size)
    }

    @Test
    fun untrackedProductsAreNeverLimited() = runBlocking {
        val p = product(stock = 0, track = false)
        sales.addToSession(runningSession(), p, 5).value()
        assertEquals(0, stockOf(p))
    }

    @Test
    fun itemsAreIncludedInTheBill() = runBlocking {
        val p = product(price = 1_000L)
        val session = runningSession()
        sales.addToSession(session, p, 2).value() // 20.00
        time.advanceMinutes(60) // 30.00 of play
        val result = sessions.finish(session).value()
        assertEquals(2_000L, result.itemsTotal.minor)
        assertEquals(5_000L, result.total.minor)
    }

    @Test
    fun laterPriceChangesDoNotAffectEarlierLines() = runBlocking {
        val p = product(price = 1_000L)
        val session = runningSession()
        sales.addToSession(session, p, 1).value()
        products.update(p, draft(price = 1_500L)).value()
        sales.addToSession(session, p, 1).value()
        assertEquals(listOf(1_000L, 1_500L), db.sessionItemDao().listFor(session).map { it.unitPriceMinor })
        assertEquals(2_500L, sessions.finish(session).value().total.minor)
    }

    @Test
    fun voidingAnItemRestocksAndRemovesItFromTheBill() = runBlocking {
        val p = product(stock = 10)
        val session = runningSession()
        val itemId = sales.addToSession(session, p, 2).value()
        assertEquals(8, stockOf(p))
        sales.voidSessionItem(itemId).value()
        assertEquals(10, stockOf(p))
        assertEquals(FailReason.INVALID_STATE, sales.voidSessionItem(itemId).failure())
        assertEquals(0L, sessions.finish(session).value().itemsTotal.minor)
        assertTrue(AuditAction.SESSION_ITEM_VOIDED in actions())
    }

    @Test
    fun itemsCannotBeAddedOrVoidedOnAFinishedSession() = runBlocking {
        val p = product(stock = 10)
        val session = runningSession()
        val itemId = sales.addToSession(session, p, 1).value()
        sessions.finish(session).value()
        assertEquals(FailReason.INVALID_STATE, sales.addToSession(session, p, 1).failure())
        assertEquals(FailReason.INVALID_STATE, sales.voidSessionItem(itemId).failure())
        assertEquals(9, stockOf(p))
    }

    @Test
    fun inactiveProductsCannotBeSold() = runBlocking {
        val p = product()
        products.setActive(p, false).value()
        assertEquals(FailReason.NOT_FOUND, sales.addToSession(runningSession(), p, 1).failure())
        assertEquals(FailReason.NOT_FOUND, sales.sell(listOf(SaleLine(p, 1)), null).failure())
    }

    // ---- stand-alone sales -----------------------------------------------------------------

    @Test
    fun standaloneSaleTotalsStockAndDiscount() = runBlocking {
        val a = product("بيبسي", 1_000L, 10)
        val b = product("شيبسي", 2_500L, 4)
        val sale = sales.sell(
            lines = listOf(SaleLine(a, 2), SaleLine(b, 1)),
            customerName = "علي",
            discount = Money(500),
            payment = SalePaymentInput(Money(4_000), PaymentMethod.CASH, null, "p1"),
        ).value()
        assertEquals(4_000L, sale.total.minor) // 20 + 25 - 5
        assertEquals(4_000L, sale.paid.minor)
        assertEquals(8, stockOf(a))
        assertEquals(3, stockOf(b))
    }

    @Test
    fun partialPaymentOnASaleLeavesADebtThatCanBeSettled() = runBlocking {
        val a = product(price = 1_000L, stock = 10)
        val sale = sales.sell(
            listOf(SaleLine(a, 3)),
            null,
            payment = SalePaymentInput(Money(1_000), PaymentMethod.CASH, null, "k1"),
        ).value()
        assertEquals(3_000L, sale.total.minor)
        assertEquals(1_000L, sale.paid.minor)

        val settled = sales.paySale(sale.saleId, Money(2_000), PaymentMethod.WALLET, "tx", "k2").value()
        assertEquals(PaymentStatus.PAID, settled.status)
        assertEquals(FailReason.OVERPAYMENT, sales.paySale(sale.saleId, Money(1), PaymentMethod.CASH, null, "k3").failure())
    }

    @Test
    fun aSaleWithoutPaymentIsFullDebt() = runBlocking {
        val a = product(price = 1_000L)
        val sale = sales.sell(listOf(SaleLine(a, 2)), "ليلى").value()
        assertEquals(0L, sale.paid.minor)
        assertEquals(0L, db.paymentDao().paidForSale(sale.saleId))
    }

    @Test
    fun theSamePaymentKeyNeverCreatesASecondSale() = runBlocking {
        val a = product(price = 1_000L, stock = 10)
        val payment = SalePaymentInput(Money(2_000), PaymentMethod.CASH, null, "same-key")
        val first = sales.sell(listOf(SaleLine(a, 2)), null, payment = payment).value()
        val second = sales.sell(listOf(SaleLine(a, 2)), null, payment = payment).value()
        assertEquals(first.saleId, second.saleId)
        assertEquals(8, stockOf(a)) // taken once
        assertEquals(1, db.paymentDao().countForSale(first.saleId))
    }

    @Test
    fun aShortLineRollsBackTheWholeSale() = runBlocking {
        val a = product("بيبسي", 1_000L, 5)
        val b = product("شيبسي", 2_000L, 1)
        val outcome = sales.sell(listOf(SaleLine(a, 2), SaleLine(b, 3)), null)
        assertEquals(FailReason.INSUFFICIENT_STOCK, outcome.failure())
        assertEquals(5, stockOf(a)) // the first line was not kept
        assertEquals(1, stockOf(b))
        assertEquals(0, sales.observeSalesBetween(0L, Long.MAX_VALUE).first().size)
    }

    @Test
    fun voidingASaleRestocksAndRefundsItsPayments() = runBlocking {
        val a = product(price = 1_000L, stock = 10)
        val sale = sales.sell(
            listOf(SaleLine(a, 2)),
            null,
            payment = SalePaymentInput(Money(2_000), PaymentMethod.CASH, null, "k1"),
        ).value()
        sales.voidSale(sale.saleId).value()
        assertEquals(10, stockOf(a))
        assertEquals(0L, db.paymentDao().observeCollectedBetween(0L, Long.MAX_VALUE).first())
        assertTrue(AuditAction.SALE_VOIDED in actions())
        assertEquals(FailReason.INVALID_STATE, sales.voidSale(sale.saleId).failure())
        assertEquals(0L, sales.observeSalesRevenueBetween(0L, Long.MAX_VALUE).first())
    }

    // ---- B2: restocking follows the flag at sale time, not the current flag ---------------

    private suspend fun switchOffTracking(productId: Long) {
        val prod = db.productDao().get(productId)!!
        products.update(
            productId,
            ProductDraft(prod.name, prod.category, prod.priceMinor, prod.costMinor, prod.stockQty, prod.lowStockThreshold, false),
        ).value()
    }

    @Test
    fun voidingAnItemAfterStockTrackingWasSwitchedOffRestoresTheStockTakenAtSaleTime() = runBlocking {
        val p = product(stock = 10) // tracked at sale time: 2 units are taken
        val session = runningSession()
        val itemId = sales.addToSession(session, p, 2).value()
        assertEquals(8, stockOf(p))
        switchOffTracking(p) // the flag changed after the sale; the line records what it took

        sales.voidSessionItem(itemId).value() // the void itself stands
        assertEquals(10, stockOf(p)) // the 2 units taken at sale time come back
        assertTrue(db.auditDao().all().none { it.action == AuditAction.STOCK_RESTORE_SKIPPED })
        assertTrue(AuditAction.SESSION_ITEM_VOIDED in actions())
    }

    @Test
    fun voidingASaleAfterStockTrackingWasSwitchedOffRestoresTheStockTakenAtSaleTime() = runBlocking {
        val a = product(price = 1_000L, stock = 10) // tracked at sale time: 2 units are taken
        val sale = sales.sell(listOf(SaleLine(a, 2)), null).value()
        assertEquals(8, stockOf(a))
        switchOffTracking(a)

        sales.voidSale(sale.saleId).value()
        assertEquals(10, stockOf(a)) // the 2 units taken at sale time come back
        assertTrue(db.auditDao().all().none { it.action == AuditAction.STOCK_RESTORE_SKIPPED })
        assertEquals("VOIDED", db.saleDao().get(sale.saleId)!!.status.name)
    }

    @Test
    fun voidingAnItemThatTookNoStockRestoresNothing() = runBlocking {
        val p = product(stock = 10, track = false) // never tracked: nothing is taken at sale time
        val session = runningSession()
        val itemId = sales.addToSession(session, p, 2).value()
        assertEquals(10, stockOf(p))

        sales.voidSessionItem(itemId).value()
        assertEquals(10, stockOf(p))
        assertTrue(db.auditDao().all().none { it.action == AuditAction.STOCK_RESTORE_SKIPPED })
    }

    // ---- products and stock ------------------------------------------------------------------

    @Test
    fun lowStockProductsAreListed() = runBlocking {
        val low = product("بيبسي", stock = 2, low = 3)
        product("شيبسي", stock = 20, low = 3)
        assertEquals(listOf(low), products.observeLowStock().first().map { it.id })
    }

    @Test
    fun stockAdjustmentsCannotGoNegativeAndAreAudited() = runBlocking {
        val p = product(stock = 5)
        assertEquals(FailReason.INSUFFICIENT_STOCK, products.adjustStock(p, -6).failure())
        assertEquals(15, products.adjustStock(p, 10, "شراء").value())
        assertEquals(15, stockOf(p))
        assertTrue(AuditAction.STOCK_ADJUSTED in actions())
    }

    @Test
    fun priceChangesAreAuditedAndDuplicateNamesRejected() = runBlocking {
        val p = product("بيبسي", 1_000L)
        products.update(p, draft("بيبسي", 1_500L)).value()
        assertTrue(AuditAction.PRODUCT_PRICE_CHANGED in actions())
        assertEquals(FailReason.DUPLICATE_NAME, products.add(draft("بيبسي")).failure())
    }

    // ---- expenses ------------------------------------------------------------------------------

    @Test
    fun expensesAddEditAndVoidAreAudited() = runBlocking {
        val id = expenses.add(ExpenseDraft(ExpenseCategory.ELECTRICITY, 5_000L, "فاتورة")).value()
        assertEquals(5_000L, expenses.observeTotalBetween(0L, Long.MAX_VALUE).first())

        expenses.update(id, ExpenseDraft(ExpenseCategory.ELECTRICITY, 6_000L, "فاتورة")).value()
        assertEquals(6_000L, expenses.observeTotalBetween(0L, Long.MAX_VALUE).first())
        assertTrue(AuditAction.EXPENSE_EDITED in actions())

        expenses.void(id).value()
        assertEquals(0L, expenses.observeTotalBetween(0L, Long.MAX_VALUE).first())
        assertEquals(0, expenses.observeBetween(0L, Long.MAX_VALUE).first().size)
        assertTrue(AuditAction.EXPENSE_VOIDED in actions())

        assertEquals(FailReason.INVALID_STATE, expenses.void(id).failure())
        assertEquals(
            FailReason.INVALID_STATE,
            expenses.update(id, ExpenseDraft(ExpenseCategory.RENT, 1_000L, null)).failure(),
        )
        assertEquals(
            FailReason.INVALID_INPUT,
            expenses.add(ExpenseDraft(ExpenseCategory.RENT, 0L, null)).failure(),
        )
    }
}
