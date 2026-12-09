package com.deeper.gamedesk.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.Operator
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Role
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.DailyClosingRepository
import com.deeper.gamedesk.data.repo.ExpenseDraft
import com.deeper.gamedesk.data.repo.ExpenseRepository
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
import com.deeper.gamedesk.data.repo.SettingsRepository
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.testutil.FakeTimeSource
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Backup/restore on real Room: an export-import round trip must leave every figure untouched. */
@RunWith(RobolectricTestRunner::class)
class BackupRepositoryTest {

    private val zone = ZoneOffset.UTC
    private lateinit var db: GameDeskDatabase
    private lateinit var time: FakeTimeSource
    private lateinit var backup: BackupRepository
    private lateinit var stations: StationRepository
    private lateinit var sessions: SessionRepository
    private lateinit var payments: PaymentRepository
    private lateinit var products: ProductRepository
    private lateinit var sales: SalesRepository
    private lateinit var expenses: ExpenseRepository
    private lateinit var reports: ReportRepository
    private lateinit var closings: DailyClosingRepository
    private lateinit var settings: SettingsRepository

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
        expenses = ExpenseRepository(db, time, audit)
        reports = ReportRepository(db)
        closings = DailyClosingRepository(db, time, audit, reports)
        settings = SettingsRepository(db.settingsDao(), audit)
        backup = BackupRepository(db, time, audit)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun <T> Outcome<T>.value(): T {
        assertTrue("expected Ok but was $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }

    /** A bit of everything, like a real working day. */
    private suspend fun seedShop() {
        val s1 = stations.add(StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE)).value()
        val pepsi = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 20, 0, true)).value()

        val session = sessions.start(s1, "أحمد").value()
        sessions.pause(session)
        sessions.resume(session)
        sales.addToSession(session, pepsi, 2).value()
        time.advanceMinutes(60)
        sessions.finish(session, Money(500)).value()
        payments.paySession(session, Money(4_500), PaymentMethod.CASH, null, "pay-1").value()

        sales.sell(
            listOf(SaleLine(pepsi, 1)),
            null,
            payment = SalePaymentInput(Money(1_000), PaymentMethod.WALLET, null, "sale-pay-1"),
        ).value()
        expenses.add(ExpenseDraft(ExpenseCategory.ELECTRICITY, 1_000L, "فاتورة")).value()
        closings.close(BusinessDay.dateOf(time.wall, zone), zone, Money(4_500), null).value()
        settings.save(settings.current().copy(shopName = "جيم ديسك", currencySymbol = "ج"))
        db.backupDao().insertOperators(listOf(Operator(id = 1, name = "tarek", role = Role.OWNER)))
    }

    private suspend fun reportTotals(): List<Long> {
        val r = reports.report(BusinessDay.startOf(BusinessDay.dateOf(time.wall, zone), zone), Long.MAX_VALUE)
        return listOf(r.totalSales.minor, r.collected.minor, r.expenses.minor, r.outstanding.minor)
    }

    @Test
    fun exportThenImportRestoresEverythingExactly() = runBlocking {
        seedShop()
        val json = backup.exportJson()
        val before = reportTotals()
        val settingsBefore = settings.current()

        // Wipe happens inside the restore itself; importing the file must rebuild the same shop.
        val summary = backup.importJson(json).value()
        assertEquals(1, summary.stations)
        assertEquals(1, summary.sessions)
        assertEquals(1, summary.products)
        assertEquals(1, summary.sales)
        assertEquals(2, summary.payments)
        assertEquals(1, summary.expenses)
        assertEquals(1, summary.closings)

        assertEquals(before, reportTotals())
        assertEquals(settingsBefore, settings.current())
        assertEquals(1, db.backupDao().allOperators().size)
        assertEquals(1, db.backupDao().allSessionPauses().size) // the one pause, resumed later
    }

    @Test
    fun exportedFileIsMarkedAsAGameDeskBackup() = runBlocking {
        seedShop()
        val root = JSONObject(backup.exportJson())
        assertEquals("gamedesk", root.getString("app"))
        assertEquals(1, root.getInt("formatVersion"))
        assertTrue(root.getJSONArray("stations").length() == 1)
    }

    @Test
    fun garbageInputChangesNothing() = runBlocking {
        seedShop()
        val before = reportTotals()
        assertEquals(FailReason.INVALID_BACKUP, (backup.importJson("this is not json") as Outcome.Fail).reason)
        assertEquals(before, reportTotals())
        assertEquals(1, db.backupDao().allStations().size)
    }

    @Test
    fun aBackupWithBrokenReferencesIsRejectedAndChangesNothing() = runBlocking {
        seedShop()
        val root = JSONObject(backup.exportJson())
        // Point the payment at a session that is not in the file.
        root.getJSONArray("payments").getJSONObject(0).put("sessionId", 999_999L)
        assertEquals(FailReason.INVALID_BACKUP, (backup.importJson(root.toString()) as Outcome.Fail).reason)
        assertEquals(2, db.backupDao().allPayments().size) // untouched
        assertEquals(1, db.backupDao().allStations().size)
    }

    @Test
    fun aBackupFromAnotherAppOrVersionIsRejected() = runBlocking {
        seedShop()
        val other = JSONObject(backup.exportJson()).put("formatVersion", 99)
        assertEquals(FailReason.INVALID_BACKUP, (backup.importJson(other.toString()) as Outcome.Fail).reason)
        assertEquals(1, db.backupDao().allStations().size)
    }
}
