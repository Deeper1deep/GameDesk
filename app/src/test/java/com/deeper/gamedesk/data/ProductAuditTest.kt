package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.db.AuditEvent
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.ProductRepository
import com.deeper.gamedesk.testutil.FakeTimeSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Every product change leaves an audit entry with the before/after values and a timestamp. */
@RunWith(RobolectricTestRunner::class)
class ProductAuditTest {

    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var products: ProductRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, GameDeskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        time = FakeTimeSource()
        products = ProductRepository(db, AuditLogger(db.auditDao(), time))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun draft(
        name: String = "بيبسي",
        category: String = "مشروبات",
        price: Long = 1_000L,
        cost: Long? = 600L,
        low: Int = 2,
        track: Boolean = true,
    ) = ProductDraft(name, category, price, cost, 10, low, track)

    private suspend fun events(action: String): List<AuditEvent> =
        db.auditDao().all().filter { it.action == action }

    private suspend fun add(): Long = (products.add(draft()) as Outcome.Ok).value

    @Test
    fun creatingAProductRecordsItsInitialValues(): Unit = runBlocking {
        val id = add()
        val entry = events(AuditAction.PRODUCT_ADDED).single()
        assertEquals(id, entry.entityId)
        assertEquals(time.wallMillis(), entry.atWall)
        val detail = entry.detail.orEmpty()
        listOf("price=1000", "cost=600", "name=بيبسي", "category=مشروبات", "lowStock=2", "track=true")
            .forEach { assertTrue("missing $it in $detail", detail.contains(it)) }
    }

    @Test
    fun renamingAndRecategorisingRecordOldAndNew(): Unit = runBlocking {
        val id = add()
        products.update(id, draft(name = "كولا", category = "عصائر"))
        val detail = events(AuditAction.PRODUCT_EDITED).single().detail.orEmpty()
        assertTrue(detail, detail.contains("name 'بيبسي'->'كولا'"))
        assertTrue(detail, detail.contains("category 'مشروبات'->'عصائر'"))
        assertTrue(events(AuditAction.PRODUCT_PRICE_CHANGED).isEmpty())
    }

    @Test
    fun priceAndCostChangesRecordBothFigures(): Unit = runBlocking {
        val id = add()
        products.update(id, draft(price = 1_500L, cost = 700L))
        val detail = events(AuditAction.PRODUCT_PRICE_CHANGED).single().detail.orEmpty()
        assertTrue(detail, detail.contains("price 1000->1500"))
        assertTrue(detail, detail.contains("cost 600->700"))
    }

    @Test
    fun stockConfigurationChangesAreRecorded(): Unit = runBlocking {
        val id = add()
        products.update(id, draft(low = 5, track = false))
        val detail = events(AuditAction.PRODUCT_EDITED).single().detail.orEmpty()
        assertTrue(detail, detail.contains("lowStock 2->5"))
        assertTrue(detail, detail.contains("track true->false"))
    }

    @Test
    fun anEditThatChangesNothingWritesNoEntry(): Unit = runBlocking {
        val id = add()
        products.update(id, draft())
        assertTrue(events(AuditAction.PRODUCT_EDITED).isEmpty())
        assertTrue(events(AuditAction.PRODUCT_PRICE_CHANGED).isEmpty())
    }

    @Test
    fun hidingAndRestoringAreRecordedAndRepeatsAreNot(): Unit = runBlocking {
        val id = add()
        products.setActive(id, false)
        products.setActive(id, false)
        val archived = events(AuditAction.PRODUCT_ARCHIVED).single()
        assertEquals(id, archived.entityId)
        assertTrue(archived.detail.orEmpty().contains("active true->false"))

        products.setActive(id, true)
        assertNotNull(events(AuditAction.PRODUCT_RESTORED).single())
    }
}
