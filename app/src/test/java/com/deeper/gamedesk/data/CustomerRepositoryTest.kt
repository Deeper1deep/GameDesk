package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.CustomerDraft
import com.deeper.gamedesk.data.repo.CustomerRepository
import com.deeper.gamedesk.data.repo.Outcome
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
 * CustomerRepository: add / edit / archive / search / points, all writes audited.
 * In-memory Room + [FakeTimeSource], the same harness as [BackupRepositoryTest].
 */
@RunWith(RobolectricTestRunner::class)
class CustomerRepositoryTest {

    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var repo: CustomerRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            GameDeskDatabase::class.java,
        ).allowMainThreadQueries().build()
        time = FakeTimeSource()
        repo = CustomerRepository(db, time, AuditLogger(db.auditDao(), time))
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
    fun add_storesTheCustomerAndReturnsItsId() = runBlocking {
        val outcome = repo.add(CustomerDraft("أحمد", "01001234567", "زبون دائم"))
        assertTrue(outcome is Outcome.Ok)
        val id = (outcome as Outcome.Ok).value
        val customer = repo.get(id)
        assertEquals("أحمد", customer?.name)
        assertEquals("01001234567", customer?.phone)
        assertEquals("زبون دائم", customer?.note)
        assertEquals(0, customer?.points)
        assertEquals(true, customer?.active)
        assertEquals(time.wall, customer?.createdAtWall)
    }

    @Test
    fun add_blankPhoneAndNoteBecomeNull() = runBlocking {
        val outcome = repo.add(CustomerDraft("سارة", "  ", ""))
        val id = (outcome as Outcome.Ok).value
        val customer = repo.get(id)
        assertNull(customer?.phone)
        assertNull(customer?.note)
    }

    @Test
    fun add_blankNameIsRefused() = runBlocking {
        val outcome = repo.add(CustomerDraft("  ", null, null))
        assertTrue(outcome is Outcome.Fail)
        assertTrue(db.customerDao().observeActive().first().isEmpty())
    }

    @Test
    fun edit_updatesNamePhoneAndNote() = runBlocking {
        val id = (repo.add(CustomerDraft("أحمد", null, null)) as Outcome.Ok).value
        val outcome = repo.update(id, CustomerDraft("أحمد محمد", "0111", "ملاحظة جديدة"))
        assertTrue(outcome is Outcome.Ok)
        val customer = repo.get(id)
        assertEquals("أحمد محمد", customer?.name)
        assertEquals("0111", customer?.phone)
        assertEquals("ملاحظة جديدة", customer?.note)
    }

    @Test
    fun edit_missingCustomerIsRefused() = runBlocking {
        assertTrue(repo.update(999, CustomerDraft("x", null, null)) is Outcome.Fail)
    }

    @Test
    fun edit_archivedCustomerIsRefused() = runBlocking {
        val id = (repo.add(CustomerDraft("أحمد", null, null)) as Outcome.Ok).value
        repo.archive(id)
        assertTrue(repo.update(id, CustomerDraft("أحمد 2", null, null)) is Outcome.Fail)
    }

    @Test
    fun archive_hidesFromTheActiveListButKeepsTheRow() = runBlocking {
        val id = (repo.add(CustomerDraft("أحمد", null, null)) as Outcome.Ok).value
        (repo.add(CustomerDraft("سارة", null, null)) as Outcome.Ok)
        assertTrue(repo.archive(id) is Outcome.Ok)
        assertEquals(listOf("سارة"), repo.observeActive().first().map { it.name })
        val archived = repo.get(id)
        assertEquals(false, archived?.active)
        assertEquals(0, archived?.points)
    }

    @Test
    fun archive_missingOrAlreadyArchivedIsRefused() = runBlocking {
        assertTrue(repo.archive(999) is Outcome.Fail)
        val id = (repo.add(CustomerDraft("أحمد", null, null)) as Outcome.Ok).value
        repo.archive(id)
        assertTrue(repo.archive(id) is Outcome.Fail)
    }

    @Test
    fun search_matchesByNameOrPhone() = runBlocking {
        (repo.add(CustomerDraft("أحمد محمد", "01001234567", null)) as Outcome.Ok)
        (repo.add(CustomerDraft("سارة علي", "01119876543", null)) as Outcome.Ok)
        assertEquals(listOf("أحمد محمد"), repo.search("أحمد").first().map { it.name })
        assertEquals(listOf("أحمد محمد"), repo.search("0100").first().map { it.name })
        assertEquals(listOf("سارة علي"), repo.search("1987").first().map { it.name })
        assertTrue(repo.search("لا يوجد").first().isEmpty())
    }

    @Test
    fun search_emptyQueryListsEveryActiveCustomer() = runBlocking {
        (repo.add(CustomerDraft("أحمد", null, null)) as Outcome.Ok)
        (repo.add(CustomerDraft("سارة", null, null)) as Outcome.Ok)
        assertEquals(listOf("أحمد", "سارة"), repo.search("").first().map { it.name })
    }

    @Test
    fun search_neverReturnsArchivedCustomers() = runBlocking {
        val id = (repo.add(CustomerDraft("أحمد", "0100", null)) as Outcome.Ok).value
        repo.archive(id)
        assertTrue(repo.search("أحمد").first().isEmpty())
    }

    @Test
    fun addPoints_addsAndReturnsTheNewBalance() = runBlocking {
        val id = (repo.add(CustomerDraft("أحمد", null, null)) as Outcome.Ok).value
        assertEquals(53, repo.addPoints(id, 53).value())
        assertEquals(60, repo.addPoints(id, 7).value())
        assertEquals(60, repo.get(id)?.points)
    }

    @Test
    fun addPoints_nonPositiveAmountIsRefused() = runBlocking {
        val id = (repo.add(CustomerDraft("أحمد", null, null)) as Outcome.Ok).value
        assertTrue(repo.addPoints(id, 0) is Outcome.Fail)
        assertTrue(repo.addPoints(id, -5) is Outcome.Fail)
        assertEquals(0, repo.get(id)?.points)
    }

    @Test
    fun spend_subtractsAndReturnsTheNewBalance() = runBlocking {
        val id = (repo.add(CustomerDraft("أحمد", null, null)) as Outcome.Ok).value
        repo.addPoints(id, 100)
        assertEquals(70, repo.spend(id, 30).value())
        assertEquals(70, repo.get(id)?.points)
    }

    @Test
    fun spend_overspendClampsAtZeroAndReturnsZero() = runBlocking {
        val id = (repo.add(CustomerDraft("أحمد", null, null)) as Outcome.Ok).value
        repo.addPoints(id, 30)
        assertEquals(0, repo.spend(id, 100).value())
        assertEquals(0, repo.get(id)?.points)
    }

    @Test
    fun spend_nonPositiveAmountIsRefused() = runBlocking {
        val id = (repo.add(CustomerDraft("أحمد", null, null)) as Outcome.Ok).value
        repo.addPoints(id, 50)
        assertTrue(repo.spend(id, 0) is Outcome.Fail)
        assertEquals(50, repo.get(id)?.points)
    }

    @Test
    fun pointsOperations_missingCustomerAreRefused() = runBlocking {
        assertTrue(repo.addPoints(999, 10) is Outcome.Fail)
        assertTrue(repo.spend(999, 10) is Outcome.Fail)
    }

    @Test
    fun writesAreAudited() = runBlocking {
        val id = (repo.add(CustomerDraft("أحمد", null, null)) as Outcome.Ok).value
        repo.update(id, CustomerDraft("أحمد محمد", null, null))
        repo.addPoints(id, 10)
        repo.spend(id, 4)
        repo.archive(id)
        val actions = db.auditDao().all().map { it.action }
        assertEquals(
            listOf("CUSTOMER_ADDED", "CUSTOMER_EDITED", "POINTS_ADDED", "POINTS_SPENT", "CUSTOMER_ARCHIVED"),
            actions,
        )
    }
}
