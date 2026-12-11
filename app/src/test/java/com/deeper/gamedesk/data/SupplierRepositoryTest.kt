package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.PaymentMethod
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
 * SupplierRepository: add / edit / archive / delete / search / balance, all writes audited.
 * In-memory Room + [FakeTimeSource], the same harness as [CustomerRepositoryTest].
 */
@RunWith(RobolectricTestRunner::class)
class SupplierRepositoryTest {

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

    private fun draft(name: String = "المورد الأول") =
        SupplierDraft(name, "01001234567", "القاهرة", "ملاحظة")

    private fun addSupplier(name: String = "المورد الأول"): Long = runBlocking {
        repo.add(draft(name)).value()
    }

    @Test
    fun add_storesTheSupplierAndReturnsItsId() = runBlocking {
        val id = repo.add(draft()).value()
        val supplier = repo.get(id)
        assertEquals("المورد الأول", supplier?.name)
        assertEquals("01001234567", supplier?.phone)
        assertEquals("القاهرة", supplier?.address)
        assertEquals("ملاحظة", supplier?.notes)
        assertEquals(false, supplier?.isArchived)
        assertEquals(time.wall, supplier?.createdAt)
        assertEquals(time.wall, supplier?.updatedAt)
    }

    @Test
    fun add_blankOptionalFieldsBecomeNull() = runBlocking {
        val id = repo.add(SupplierDraft("مورد", "  ", "", "  ")).value()
        val supplier = repo.get(id)
        assertNull(supplier?.phone)
        assertNull(supplier?.address)
        assertNull(supplier?.notes)
    }

    @Test
    fun add_blankNameIsRefused() = runBlocking {
        assertEquals(FailReason.INVALID_INPUT, repo.add(SupplierDraft("  ", null, null, null)).reason())
    }

    @Test
    fun update_editsFieldsAndMovesUpdatedAt() = runBlocking {
        val id = addSupplier()
        time.advanceMillis(60_000)
        repo.update(id, SupplierDraft("المورد الجديد", "0111", null, null)).value()
        val supplier = repo.get(id)
        assertEquals("المورد الجديد", supplier?.name)
        assertEquals("0111", supplier?.phone)
        assertNull(supplier?.address)
        assertEquals(time.wall, supplier?.updatedAt)
    }

    @Test
    fun update_blankNameIsRefused() = runBlocking {
        val id = addSupplier()
        assertEquals(FailReason.INVALID_INPUT, repo.update(id, SupplierDraft(" ", null, null, null)).reason())
    }

    @Test
    fun update_missingSupplierIsNotFound() = runBlocking {
        assertEquals(FailReason.NOT_FOUND, repo.update(999, draft()).reason())
    }

    @Test
    fun update_archivedSupplierIsNotFound() = runBlocking {
        val id = addSupplier()
        repo.archive(id).value()
        assertEquals(FailReason.NOT_FOUND, repo.update(id, draft("غيره")).reason())
    }

    @Test
    fun archive_hidesFromActiveAndShowsInArchived() = runBlocking {
        val id = addSupplier()
        repo.archive(id).value()
        assertEquals(true, repo.get(id)?.isArchived)
        assertTrue(repo.observeActive().first().isEmpty())
        assertEquals(listOf(id), repo.observeArchived().first().map { it.id })
    }

    @Test
    fun archive_missingOrAlreadyArchivedIsNotFound() = runBlocking {
        assertEquals(FailReason.NOT_FOUND, repo.archive(999).reason())
        val id = addSupplier()
        repo.archive(id).value()
        assertEquals(FailReason.NOT_FOUND, repo.archive(id).reason())
    }

    @Test
    fun delete_withoutHistoryRemovesTheSupplier() = runBlocking {
        val id = addSupplier()
        repo.delete(id).value()
        assertNull(repo.get(id))
        assertTrue(repo.observeActive().first().isEmpty())
    }

    @Test
    fun delete_missingSupplierIsNotFound() = runBlocking {
        assertEquals(FailReason.NOT_FOUND, repo.delete(999).reason())
    }

    @Test
    fun delete_withPurchaseHistoryIsRefused() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        repo.createPurchase(
            PurchaseDraft(
                supplierId,
                listOf(PurchaseLineInput(productId, 1, 1_000)),
                paidMinor = 0,
                paidMethod = null,
                notes = null,
            ),
        ).value()
        assertEquals(FailReason.INVALID_STATE, repo.delete(supplierId).reason())
        assertEquals("المورد الأول", repo.get(supplierId)?.name)
    }

    @Test
    fun delete_withPaymentHistoryIsRefused() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        val purchaseId = repo.createPurchase(
            PurchaseDraft(
                supplierId,
                listOf(PurchaseLineInput(productId, 1, 1_000)),
                paidMinor = 0,
                paidMethod = null,
                notes = null,
            ),
        ).value()
        repo.recordPayment(
            SupplierPaymentDraft(supplierId, purchaseId, 500, PaymentMethod.CASH, null),
        ).value()
        assertEquals(FailReason.INVALID_STATE, repo.delete(supplierId).reason())
    }

    @Test
    fun search_matchesNameOrPhone() = runBlocking {
        val first = addSupplier("أحمد للتجارة")
        // A different phone: the draft() default is shared, and a phone search
        // must match only the supplier who actually has that number.
        repo.add(draft("محمد").copy(phone = "01112223333")).value()
        assertEquals(listOf(first), repo.search("أحمد", false).first().map { it.id })
        assertEquals(listOf(first), repo.search("01001234567", false).first().map { it.id })
        assertTrue(repo.search("لا يوجد", false).first().isEmpty())
    }

    @Test
    fun search_percentInQueryDoesNotWidenTheSearch() = runBlocking {
        addSupplier("أحمد")
        // `instr` is a plain substring match: "%" matches nothing, not everything.
        assertTrue(repo.search("%", false).first().isEmpty())
    }

    @Test
    fun search_archivedFlagSelectsTheOtherList() = runBlocking {
        val id = addSupplier()
        repo.archive(id).value()
        assertTrue(repo.search("", false).first().isEmpty())
        assertEquals(listOf(id), repo.search("", true).first().map { it.id })
    }

    @Test
    fun searchWithBalance_attachesTheOutstandingBalance() = runBlocking {
        val supplierId = addSupplier()
        val productId = seedProduct()
        repo.createPurchase(
            PurchaseDraft(
                supplierId,
                listOf(PurchaseLineInput(productId, 2, 1_000)),
                paidMinor = 500,
                paidMethod = PaymentMethod.CASH,
                notes = null,
            ),
        ).value()
        val row = repo.searchWithBalance("", false).first().single()
        assertEquals(supplierId, row.supplier.id)
        assertEquals(1_500L, row.balance)
    }

    @Test
    fun balanceAndDetails_areZeroWithoutHistory() = runBlocking {
        val id = addSupplier()
        assertEquals(0L, repo.balance(id))
        val details = repo.details(id)
        assertEquals(0L, details?.totalPurchases)
        assertEquals(0L, details?.totalPayments)
        assertEquals(0L, details?.balance)
    }

    @Test
    fun writesAreAudited() = runBlocking {
        val id = repo.add(draft()).value()
        repo.update(id, draft("المورد الجديد"))
        repo.archive(id)
        val actions = db.auditDao().all().map { it.action }
        assertEquals(
            listOf("SUPPLIER_ADDED", "SUPPLIER_EDITED", "SUPPLIER_ARCHIVED"),
            actions,
        )
    }

    @Test
    fun delete_isAudited() = runBlocking {
        val id = addSupplier()
        repo.delete(id).value()
        assertEquals(listOf("SUPPLIER_ADDED", "SUPPLIER_DELETED"), db.auditDao().all().map { it.action })
    }

    private fun seedProduct(): Long = runBlocking {
        db.productDao().insert(
            com.deeper.gamedesk.data.db.Product(
                name = "بيبسي",
                category = "مشروبات",
                priceMinor = 1_000,
                costMinor = null,
                stockQty = 0,
                lowStockThreshold = 0,
                trackStock = true,
                active = true,
            ),
        )
    }
}
