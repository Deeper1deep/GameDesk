package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PurchaseDraft
import com.deeper.gamedesk.data.repo.PurchaseLineInput
import com.deeper.gamedesk.data.repo.SupplierDraft
import com.deeper.gamedesk.data.repo.SupplierRepository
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
 * Supplier purchases: totals are computed from the lines, stock grows only for
 * tracked products, the initial payment is a linked payment row, and a failed
 * purchase writes nothing. In-memory Room + [FakeTimeSource].
 */
@RunWith(RobolectricTestRunner::class)
class SupplierPurchaseTest {

    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var repo: SupplierRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            GameDeskDatabase::class.java,
        ).allowMainThreadQueries().build()
        time = FakeTimeSource()
        repo = SupplierRepository(db, time, AuditLogger(db.auditDao(), time))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun <T> Outcome<T>.value(): T {
        assertTrue("expected Ok but was $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }

    private fun Outcome<*>.reason(): FailReason {
        assertTrue("expected Fail but was $this", this is Outcome.Fail)
        return (this as Outcome.Fail).reason
    }

    private fun addSupplier(): Long = runBlocking {
        repo.add(SupplierDraft("المورد الأول", null, null, null)).value()
    }

    private fun seedProduct(
        name: String = "بيبسي",
        stockQty: Int = 10,
        trackStock: Boolean = true,
        active: Boolean = true,
    ): Long = runBlocking {
        db.productDao().insert(
            Product(
                name = name,
                category = "مشروبات",
                priceMinor = 1_000,
                stockQty = stockQty,
                trackStock = trackStock,
                active = active,
            ),
        )
    }

    private fun purchase(
        supplierId: Long,
        items: List<PurchaseLineInput>,
        paidMinor: Long = 0,
        paidMethod: PaymentMethod? = null,
    ) = PurchaseDraft(supplierId, items, paidMinor, paidMethod, null)

    @Test
    fun createPurchase_computesTotalAndStoresItemsWithNameSnapshot() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        val otherId = seedProduct("شيبسي", stockQty = 0)
        val id = repo.createPurchase(
            purchase(
                supplierId,
                listOf(PurchaseLineInput(productId, 3, 2_000), PurchaseLineInput(otherId, 1, 500)),
            ),
        ).value()
        val withItems = repo.purchaseWithItems(id)
        assertEquals(6_500L, withItems?.purchase?.totalAmount)
        assertEquals(0L, withItems?.purchase?.paidAmount)
        assertEquals(time.wall, withItems?.purchase?.purchaseDate)
        assertEquals(
            listOf("بيبسي" to 3, "شيبسي" to 1),
            withItems?.items?.map { it.productName to it.quantity },
        )
        assertEquals(listOf(6_000L, 500L), withItems?.items?.map { it.lineTotal })
    }

    @Test
    fun createPurchase_addsStockOnlyForTrackedProducts() = runBlocking {
        val supplierId = addSupplier()
        val tracked = seedProduct("بيبسي", stockQty = 10, trackStock = true)
        val untracked = seedProduct("ثلج", stockQty = 5, trackStock = false)
        repo.createPurchase(
            purchase(
                supplierId,
                listOf(PurchaseLineInput(tracked, 3, 2_000), PurchaseLineInput(untracked, 4, 100)),
            ),
        ).value()
        assertEquals(13, db.productDao().get(tracked)?.stockQty)
        assertEquals(5, db.productDao().get(untracked)?.stockQty)
    }

    @Test
    fun createPurchase_initialPaymentIsALinkedPaymentRow() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        val id = repo.createPurchase(
            purchase(
                supplierId,
                listOf(PurchaseLineInput(productId, 1, 2_000)),
                paidMinor = 500,
                paidMethod = PaymentMethod.CASH,
            ),
        ).value()
        val withItems = repo.purchaseWithItems(id)
        assertEquals(500L, withItems?.purchase?.paidAmount)
        // The initial payment is recorded once as a linked payment row…
        val payments = repo.observePayments(supplierId).first()
        assertEquals(1, payments.size)
        assertEquals(id, payments.single().purchaseId)
        assertEquals(500L, payments.single().amount)
        assertEquals("CASH", payments.single().paymentMethod)
        // …and the remaining balance counts it exactly once.
        assertEquals(1_500L, repo.purchaseRemaining(id))
        assertEquals(1_500L, repo.balance(supplierId))
    }

    @Test
    fun createPurchase_paidInFullLeavesNothingOwed() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        val id = repo.createPurchase(
            purchase(
                supplierId,
                listOf(PurchaseLineInput(productId, 2, 1_000)),
                paidMinor = 2_000,
                paidMethod = PaymentMethod.WALLET,
            ),
        ).value()
        assertEquals(0L, repo.purchaseRemaining(id))
        assertEquals(0L, repo.balance(supplierId))
    }

    @Test
    fun createPurchase_paidMoreThanTotalIsOverpaymentAndWritesNothing() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        val outcome = repo.createPurchase(
            purchase(
                supplierId,
                listOf(PurchaseLineInput(productId, 1, 1_000)),
                paidMinor = 1_001,
                paidMethod = PaymentMethod.CASH,
            ),
        )
        assertEquals(FailReason.OVERPAYMENT, outcome.reason())
        assertTrue(repo.observePurchases(supplierId).first().isEmpty())
        assertEquals(10, db.productDao().get(productId)?.stockQty)
        assertTrue(repo.observePayments(supplierId).first().isEmpty())
    }

    @Test
    fun createPurchase_missingOrArchivedSupplierIsNotFound() = runBlocking {
        val productId = seedProduct()
        assertEquals(
            FailReason.NOT_FOUND,
            repo.createPurchase(purchase(999, listOf(PurchaseLineInput(productId, 1, 1_000)))).reason(),
        )
        val supplierId = addSupplier()
        repo.archive(supplierId).value()
        assertEquals(
            FailReason.NOT_FOUND,
            repo.createPurchase(purchase(supplierId, listOf(PurchaseLineInput(productId, 1, 1_000)))).reason(),
        )
    }

    @Test
    fun createPurchase_emptyItemsIsRefused() = runBlocking {
        val supplierId = addSupplier()
        assertEquals(
            FailReason.INVALID_INPUT,
            repo.createPurchase(purchase(supplierId, emptyList())).reason(),
        )
    }

    @Test
    fun createPurchase_badQuantitiesAndCostsAreRefused() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        for (items in listOf(
            listOf(PurchaseLineInput(productId, 0, 1_000)),
            listOf(PurchaseLineInput(productId, 1_000, 1_000)),
            listOf(PurchaseLineInput(productId, 1, -1)),
        )) {
            assertEquals(FailReason.INVALID_INPUT, repo.createPurchase(purchase(supplierId, items)).reason())
        }
        assertTrue(repo.observePurchases(supplierId).first().isEmpty())
    }

    @Test
    fun createPurchase_missingOrInactiveProductIsNotFound() = runBlocking {
        val supplierId = addSupplier()
        val inactive = seedProduct("قديم", active = false)
        assertEquals(
            FailReason.NOT_FOUND,
            repo.createPurchase(purchase(supplierId, listOf(PurchaseLineInput(999, 1, 1_000)))).reason(),
        )
        assertEquals(
            FailReason.NOT_FOUND,
            repo.createPurchase(purchase(supplierId, listOf(PurchaseLineInput(inactive, 1, 1_000)))).reason(),
        )
    }

    @Test
    fun createPurchase_paidWithoutMethodIsRefused() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        assertEquals(
            FailReason.INVALID_INPUT,
            repo.createPurchase(
                purchase(supplierId, listOf(PurchaseLineInput(productId, 1, 1_000)), paidMinor = 100),
            ).reason(),
        )
    }

    @Test
    fun createPurchase_allZeroCostLinesAreRefused() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        assertEquals(
            FailReason.INVALID_INPUT,
            repo.createPurchase(purchase(supplierId, listOf(PurchaseLineInput(productId, 2, 0)))).reason(),
        )
    }

    @Test
    fun createPurchase_overflowLineTotalIsRefused() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        assertEquals(
            FailReason.INVALID_INPUT,
            repo.createPurchase(
                purchase(supplierId, listOf(PurchaseLineInput(productId, 2, Long.MAX_VALUE))),
            ).reason(),
        )
        assertTrue(repo.observePurchases(supplierId).first().isEmpty())
    }

    @Test
    fun createPurchase_duplicateProductRowsAddStockForBoth() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct(stockQty = 0)
        val id = repo.createPurchase(
            purchase(
                supplierId,
                listOf(
                    PurchaseLineInput(productId, 2, 1_000),
                    PurchaseLineInput(productId, 3, 1_200),
                ),
            ),
        ).value()
        assertEquals(5_600L, repo.purchaseWithItems(id)?.purchase?.totalAmount)
        assertEquals(5, db.productDao().get(productId)?.stockQty)
    }

    @Test
    fun createPurchase_failedPurchaseWritesNothingAtAll() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        // One good line and one missing product: the whole purchase must roll back.
        assertEquals(
            FailReason.NOT_FOUND,
            repo.createPurchase(
                purchase(
                    supplierId,
                    listOf(PurchaseLineInput(productId, 1, 1_000), PurchaseLineInput(999, 1, 1_000)),
                ),
            ).reason(),
        )
        assertTrue(repo.observePurchases(supplierId).first().isEmpty())
        assertEquals(10, db.productDao().get(productId)?.stockQty)
        assertTrue(db.auditDao().all().none { it.action == "SUPPLIER_PURCHASE_RECORDED" })
    }

    @Test
    fun createPurchase_isAudited() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        repo.createPurchase(purchase(supplierId, listOf(PurchaseLineInput(productId, 1, 1_000)))).value()
        assertEquals(
            listOf("SUPPLIER_ADDED", "SUPPLIER_PURCHASE_RECORDED"),
            db.auditDao().all().map { it.action },
        )
    }
}
