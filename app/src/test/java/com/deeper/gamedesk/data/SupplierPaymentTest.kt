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
import com.deeper.gamedesk.data.repo.SupplierPaymentDraft
import com.deeper.gamedesk.data.repo.SupplierRepository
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
 * Supplier payments: linked payments stay within their purchase, general payments
 * stay within the supplier balance, and the balance can never go negative.
 * In-memory Room + [FakeTimeSource].
 */
@RunWith(RobolectricTestRunner::class)
class SupplierPaymentTest {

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

    private fun addSupplier(name: String = "المورد الأول"): Long = runBlocking {
        repo.add(SupplierDraft(name, null, null, null)).value()
    }

    private fun seedProduct(): Long = runBlocking {
        db.productDao().insert(
            Product(name = "بيبسي", category = "مشروبات", priceMinor = 1_000),
        )
    }

    /** A 10,000-piastre purchase, unpaid unless [paidMinor] is given. */
    private fun addPurchase(supplierId: Long, paidMinor: Long = 0): Long = runBlocking {
        val productId = seedProduct()
        repo.createPurchase(
            PurchaseDraft(
                supplierId,
                listOf(PurchaseLineInput(productId, 5, 2_000)),
                paidMinor = paidMinor,
                paidMethod = if (paidMinor > 0) PaymentMethod.CASH else null,
                notes = null,
            ),
        ).value()
    }

    private fun pay(
        supplierId: Long,
        purchaseId: Long? = null,
        amountMinor: Long,
        method: PaymentMethod = PaymentMethod.CASH,
    ) = SupplierPaymentDraft(supplierId, purchaseId, amountMinor, method, null)

    @Test
    fun recordPayment_generalPaymentReducesTheBalance() = runBlocking {
        val supplierId = addSupplier()
        addPurchase(supplierId)
        val id = repo.recordPayment(pay(supplierId, amountMinor = 4_000, method = PaymentMethod.BANK_TRANSFER)).value()
        val payment = repo.observePayments(supplierId).first().single { it.id == id }
        assertEquals(4_000L, payment.amount)
        assertEquals("BANK_TRANSFER", payment.paymentMethod)
        assertNull(payment.purchaseId)
        assertEquals(time.wall, payment.paymentDate)
        assertEquals(6_000L, repo.balance(supplierId))
    }

    @Test
    fun recordPayment_linkedPaymentReducesThePurchaseRemaining() = runBlocking {
        val supplierId = addSupplier()
        val purchaseId = addPurchase(supplierId)
        repo.recordPayment(pay(supplierId, purchaseId, 4_000)).value()
        assertEquals(6_000L, repo.purchaseRemaining(purchaseId))
        assertEquals(4_000L, repo.purchaseWithItems(purchaseId)?.purchase?.paidAmount)
        assertEquals(6_000L, repo.balance(supplierId))
    }

    @Test
    fun recordPayment_payingAPurchaseInFullThenAgainIsOverpayment() = runBlocking {
        val supplierId = addSupplier()
        val purchaseId = addPurchase(supplierId)
        repo.recordPayment(pay(supplierId, purchaseId, 10_000)).value()
        assertEquals(0L, repo.purchaseRemaining(purchaseId))
        assertEquals(0L, repo.balance(supplierId))
        assertEquals(
            FailReason.OVERPAYMENT,
            repo.recordPayment(pay(supplierId, purchaseId, 1)).reason(),
        )
    }

    @Test
    fun recordPayment_linkedPaymentOverTheRemainingIsOverpaymentAndWritesNothing() = runBlocking {
        val supplierId = addSupplier()
        val purchaseId = addPurchase(supplierId)
        repo.recordPayment(pay(supplierId, purchaseId, 6_000)).value()
        assertEquals(
            FailReason.OVERPAYMENT,
            repo.recordPayment(pay(supplierId, purchaseId, 4_001)).reason(),
        )
        assertEquals(4_000L, repo.purchaseRemaining(purchaseId))
        assertEquals(1, repo.observePayments(supplierId).first().size)
    }

    @Test
    fun recordPayment_generalPaymentOverTheBalanceIsOverpayment() = runBlocking {
        val supplierId = addSupplier()
        addPurchase(supplierId)
        assertEquals(
            FailReason.OVERPAYMENT,
            repo.recordPayment(pay(supplierId, amountMinor = 10_001)).reason(),
        )
        assertEquals(10_000L, repo.balance(supplierId))
        assertTrue(repo.observePayments(supplierId).first().isEmpty())
    }

    @Test
    fun recordPayment_initialPaymentCountsExactlyOnce() = runBlocking {
        val supplierId = addSupplier()
        // 2,000 paid at creation out of 10,000: 8,000 is still owed, not 6,000.
        val purchaseId = addPurchase(supplierId, paidMinor = 2_000)
        assertEquals(8_000L, repo.purchaseRemaining(purchaseId))
        repo.recordPayment(pay(supplierId, purchaseId, 8_000)).value()
        assertEquals(0L, repo.purchaseRemaining(purchaseId))
        assertEquals(0L, repo.balance(supplierId))
        assertEquals(
            FailReason.OVERPAYMENT,
            repo.recordPayment(pay(supplierId, purchaseId, 1)).reason(),
        )
    }

    @Test
    fun recordPayment_zeroOrNegativeAmountIsRefused() = runBlocking {
        val supplierId = addSupplier()
        val purchaseId = addPurchase(supplierId)
        assertEquals(FailReason.INVALID_INPUT, repo.recordPayment(pay(supplierId, purchaseId, 0)).reason())
        assertEquals(FailReason.INVALID_INPUT, repo.recordPayment(pay(supplierId, amountMinor = -100)).reason())
    }

    @Test
    fun recordPayment_missingSupplierOrPurchaseIsNotFound() = runBlocking {
        assertEquals(
            FailReason.NOT_FOUND,
            repo.recordPayment(pay(999, amountMinor = 100)).reason(),
        )
        val supplierId = addSupplier()
        assertEquals(
            FailReason.NOT_FOUND,
            repo.recordPayment(pay(supplierId, 999, 100)).reason(),
        )
    }

    @Test
    fun recordPayment_purchaseOfAnotherSupplierIsRefused() = runBlocking {
        val first = addSupplier("الأول")
        val second = addSupplier("الثاني")
        val purchaseId = addPurchase(first)
        assertEquals(
            FailReason.INVALID_INPUT,
            repo.recordPayment(pay(second, purchaseId, 100)).reason(),
        )
        assertEquals(10_000L, repo.balance(first))
    }

    @Test
    fun recordPayment_archivedSupplierCanStillBePaid() = runBlocking {
        val supplierId = addSupplier()
        val purchaseId = addPurchase(supplierId)
        repo.archive(supplierId).value()
        repo.recordPayment(pay(supplierId, purchaseId, 5_000)).value()
        assertEquals(5_000L, repo.balance(supplierId))
    }

    @Test
    fun recordPayment_generalPaymentAcrossTwoPurchases() = runBlocking {
        val supplierId = addSupplier()
        addPurchase(supplierId)
        addPurchase(supplierId)
        repo.recordPayment(pay(supplierId, amountMinor = 15_000)).value()
        assertEquals(5_000L, repo.balance(supplierId))
        val details = repo.details(supplierId)
        assertEquals(20_000L, details?.totalPurchases)
        assertEquals(15_000L, details?.totalPayments)
        assertEquals(5_000L, details?.balance)
    }

    @Test
    fun recordPayment_notesAreTrimmedAndBlankBecomesNull() = runBlocking {
        val supplierId = addSupplier()
        addPurchase(supplierId)
        val id = repo.recordPayment(
            SupplierPaymentDraft(supplierId, null, 100, PaymentMethod.CARD, "  "),
        ).value()
        assertNull(repo.observePayments(supplierId).first().single { it.id == id }.notes)
    }

    @Test
    fun recordPayment_isAudited() = runBlocking {
        val supplierId = addSupplier()
        val purchaseId = addPurchase(supplierId)
        repo.recordPayment(pay(supplierId, purchaseId, 1_000)).value()
        assertEquals(
            listOf("SUPPLIER_ADDED", "SUPPLIER_PURCHASE_RECORDED", "SUPPLIER_PAYMENT_RECORDED"),
            db.auditDao().all().map { it.action },
        )
    }
}
