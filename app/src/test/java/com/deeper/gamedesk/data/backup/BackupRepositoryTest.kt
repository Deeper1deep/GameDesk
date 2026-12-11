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
import com.deeper.gamedesk.data.repo.CustomerDraft
import com.deeper.gamedesk.data.repo.CustomerRepository
import com.deeper.gamedesk.data.repo.DailyClosingRepository
import com.deeper.gamedesk.data.repo.ExpenseDraft
import com.deeper.gamedesk.data.repo.ExpenseRepository
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PaymentRepository
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.ProductRepository
import com.deeper.gamedesk.data.repo.PurchaseDraft
import com.deeper.gamedesk.data.repo.PurchaseLineInput
import com.deeper.gamedesk.data.repo.ReportRepository
import com.deeper.gamedesk.data.repo.SaleLine
import com.deeper.gamedesk.data.repo.SalePaymentInput
import com.deeper.gamedesk.data.repo.SalesRepository
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.SettingsRepository
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.data.repo.SupplierDraft
import com.deeper.gamedesk.data.repo.SupplierPaymentDraft
import com.deeper.gamedesk.data.repo.SupplierRepository
import com.deeper.gamedesk.testutil.FakeTimeSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    private lateinit var customers: CustomerRepository
    private lateinit var stations: StationRepository
    private lateinit var sessions: SessionRepository
    private lateinit var payments: PaymentRepository
    private lateinit var products: ProductRepository
    private lateinit var suppliers: SupplierRepository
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
        customers = CustomerRepository(db, time, audit)
        stations = StationRepository(db, time, audit)
        sessions = SessionRepository(db, time, audit)
        payments = PaymentRepository(db, time, audit)
        products = ProductRepository(db, audit)
        suppliers = SupplierRepository(db, time, audit)
        sales = SalesRepository(db, time, audit)
        expenses = ExpenseRepository(db, time, audit)
        reports = ReportRepository(db)
        closings = DailyClosingRepository(db, time, audit, reports)
        settings = SettingsRepository(db, audit)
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

    private fun Outcome<*>.failure(): FailReason {
        assertTrue("expected Fail but was $this", this is Outcome.Fail)
        return (this as Outcome.Fail).reason
    }

    /** Export through the streaming path, exactly as the app does it. */
    private suspend fun exportText(): String {
        val out = ByteArrayOutputStream()
        backup.exportTo(out)
        return out.toString(Charsets.UTF_8.name())
    }

    /** A v3 export downgraded to the legacy v1 shape: no checksum, formatVersion 1. */
    private fun JSONObject.asV1(): JSONObject {
        remove("checksum")
        put("formatVersion", 1)
        return this
    }

    /**
     * Exports the current (seeded) shop, mutates the document, and asserts the import is
     * rejected with the data intact. The seed happens once per test; a rejected import
     * leaves the shop untouched, so several mutations can be tried in a row.
     */
    private suspend fun assertRejected(mutate: (JSONObject) -> Unit) {
        val before = reportTotals()
        val root = JSONObject(exportText())
        mutate(root)
        assertEquals(FailReason.INVALID_BACKUP, backup.importJson(root.toString()).failure())
        assertEquals(before, reportTotals())
        assertEquals(1, db.backupDao().allStations().size)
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
        // A5: only a day that is over can be closed. The seeded day is today until the
        // clock moves, so advance a day first and close the seeded day, not today.
        // Closing today would return INVALID_INPUT and every test using seedShop would
        // die here, before any export/import runs.
        val closedDay = BusinessDay.dateOf(time.wall, zone)
        time.advanceMinutes(24 * 60)
        closings.close(closedDay, zone, Money(4_500), null).value()
        settings.save(settings.current().copy(shopName = "جيم ديسك", currencySymbol = "ج"))
        db.backupDao().insertOperators(listOf(Operator(id = 1, name = "tarek", role = Role.OWNER)))
    }

    private suspend fun reportTotals(): List<Long> {
        // The clock is a day past the seeded day by the time a test reads totals
        // (seedShop advances it to close that day), so anchor the range at 0
        // instead of the start of the current day, or the seeded day's figures
        // would fall outside the window and every total would read 0.
        val r = reports.report(0, Long.MAX_VALUE).value()
        return listOf(r.totalSales.minor, r.collected.minor, r.expenses.minor, r.outstanding.minor)
    }

    @Test
    fun exportThenImportRestoresEverythingExactly() = runBlocking {
        seedShop()
        val json = exportText()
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
        // The restore itself is audited, inside the same transaction as the data.
        assertTrue(db.auditDao().all().any { it.action == "BACKUP_RESTORED" })
    }

    @Test
    fun exportedFileIsMarkedAsAGameDeskBackup() = runBlocking {
        seedShop()
        val root = JSONObject(exportText())
        assertEquals("gamedesk", root.getString("app"))
        assertEquals(5, root.getInt("formatVersion"))
        assertTrue(root.getJSONArray("stations").length() == 1)
        // v3 carries a SHA-256 checksum over the canonical document.
        assertTrue(root.getString("checksum").matches(Regex("[0-9a-f]{64}")))
    }

    @Test
    fun exportNeverContainsPinMaterial() = runBlocking {
        seedShop()
        settings.setPin(null, "1234")
        db.backupDao().insertOperators(
            listOf(Operator(id = 2, name = "عامل", role = Role.EMPLOYEE, pinHash = "hash", pinSalt = "salt")),
        )
        val text = exportText()
        assertFalse(text.contains("pinHash"))
        assertFalse(text.contains("pinSalt"))
    }

    @Test
    fun v1BackupWithPinHashesImportsButPinsAreStripped() = runBlocking {
        seedShop()
        settings.setPin(null, "1234")
        val root = JSONObject(exportText()).asV1()
        // A v1 file as it used to be written: PIN hashes in settings and in an operator.
        root.getJSONObject("settings").put("pinHash", "oldhash").put("pinSalt", "oldsalt")
        root.getJSONArray("operators").getJSONObject(0).put("pinHash", "ophash").put("pinSalt", "opsalt")
        val summary = backup.importJson(root.toString()).value()
        assertEquals(1, summary.stations)
        // The data came back, but no PIN material did: the owner must set a PIN again.
        assertNull(settings.current().pinHash)
        assertNull(settings.current().pinSalt)
        assertFalse(settings.verifyPin("1234"))
        assertNull(db.backupDao().allOperators().single().pinHash)
        assertNull(db.backupDao().allOperators().single().pinSalt)
    }

    @Test
    fun tamperedV2BackupIsRejectedByItsChecksum() = runBlocking {
        seedShop()
        assertRejected { root ->
            root.getJSONArray("payments").getJSONObject(0).put("amountMinor", 999_999L)
        }
    }

    @Test
    fun customersRoundTripKeepsCustomersAndLinks() = runBlocking {
        val customerId = customers.add(CustomerDraft("أحمد", "01001234567", "زبون دائم")).value()
        customers.addPoints(customerId, 42).value()
        val station = stations.add(
            StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE),
        ).value()
        val session = sessions.start(station, "أحمد", customerId = customerId).value()
        time.advanceMinutes(60)
        sessions.finish(session, Money.ZERO).value()
        val pepsi = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 20, 0, true)).value()
        // Neither the session nor the sale is paid here, so the 42 points are exactly
        // what the export must carry — no earning mixed into the round trip.
        sales.sell(listOf(SaleLine(pepsi, 1)), null, customerId = customerId).value()

        val json = exportText()
        val summary = backup.importJson(json).value()
        assertEquals(1, summary.stations)
        assertEquals(1, summary.sessions)
        assertEquals(1, summary.sales)

        val restored = db.backupDao().allCustomers().single()
        assertEquals(customerId, restored.id)
        assertEquals("أحمد", restored.name)
        assertEquals("01001234567", restored.phone)
        assertEquals("زبون دائم", restored.note)
        assertEquals(42, restored.points)
        assertEquals(true, restored.active)
        assertEquals(customerId, db.backupDao().allSessions().single().customerId)
        assertEquals(customerId, db.backupDao().allSales().single().customerId)
    }

    @Test
    fun v2BackupWithoutCustomersStillImports() = runBlocking {
        seedShop()
        // A genuine v2 file: no customers section, no customerId on sessions or
        // sales, and a checksum over the v2 field list — computed by production's
        // own computeChecksum, so the forged file hashes exactly like a real v2
        // export. The field list is the v2 format contract (no customers section).
        val root = JSONObject(exportText())
        root.remove("customers")
        root.put("formatVersion", 2)
        root.remove("checksum")
        val v2Fields = listOf(
            "app", "formatVersion", "exportedAtWall", "settings", "stations",
            "sessions", "sessionPauses", "sessionItems", "products", "sales",
            "saleItems", "payments", "expenses", "dailyClosings", "operators", "auditEvents",
        )
        root.put("checksum", backup.computeChecksum(v2Fields.map { it to root.get(it) }.asSequence()))

        val summary = backup.importJson(root.toString()).value()
        assertEquals(1, summary.stations)
        assertEquals(1, summary.sessions)
        assertEquals(1, summary.sales)
        // v2 predates customers: nothing was imported, and the rows read as walk-ins.
        assertTrue(db.backupDao().allCustomers().isEmpty())
        assertNull(db.backupDao().allSessions().single().customerId)
        assertNull(db.backupDao().allSales().single().customerId)
    }

    @Test
    fun suppliersRoundTripKeepsSuppliersPurchasesAndPayments() = runBlocking {
        val supplierId = suppliers.add(SupplierDraft("المورد الأول", "0100", "القاهرة", "ملاحظة")).value()
        val pepsi = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 20, 0, true)).value()
        val purchaseId = suppliers.createPurchase(
            PurchaseDraft(
                supplierId,
                listOf(PurchaseLineInput(pepsi, 3, 2_000)),
                paidMinor = 1_500,
                paidMethod = PaymentMethod.CASH,
                notes = "فاتورة ١",
            ),
        ).value()
        suppliers.recordPayment(
            SupplierPaymentDraft(supplierId, null, 1_000, PaymentMethod.WALLET, null),
        ).value()

        val json = exportText()
        val root = JSONObject(json)
        assertEquals(5, root.getInt("formatVersion"))
        assertEquals(1, root.getJSONArray("suppliers").length())
        assertEquals(1, root.getJSONArray("supplier_purchases").length())
        assertEquals(1, root.getJSONArray("supplier_purchase_items").length())
        assertEquals(2, root.getJSONArray("supplier_payments").length())
        backup.importJson(json).value()

        val restoredSupplier = db.backupDao().allSuppliers().single()
        assertEquals(supplierId, restoredSupplier.id)
        assertEquals("المورد الأول", restoredSupplier.name)
        assertEquals("0100", restoredSupplier.phone)
        assertEquals("القاهرة", restoredSupplier.address)
        assertEquals("ملاحظة", restoredSupplier.notes)
        assertEquals(false, restoredSupplier.isArchived)

        val restoredPurchase = db.backupDao().allSupplierPurchases().single()
        assertEquals(purchaseId, restoredPurchase.id)
        assertEquals(supplierId, restoredPurchase.supplierId)
        assertEquals(6_000L, restoredPurchase.totalAmount)
        assertEquals(1_500L, restoredPurchase.paidAmount)
        assertEquals("فاتورة ١", restoredPurchase.notes)

        val item = db.backupDao().allSupplierPurchaseItems().single()
        assertEquals(purchaseId, item.purchaseId)
        assertEquals(pepsi, item.productId)
        assertEquals("بيبسي", item.productName)
        assertEquals(3, item.quantity)
        assertEquals(2_000L, item.unitCost)
        assertEquals(6_000L, item.lineTotal)

        val payments = db.backupDao().allSupplierPayments().sortedBy { it.id }
        assertEquals(2, payments.size)
        assertEquals(purchaseId, payments[0].purchaseId)
        assertEquals(1_500L, payments[0].amount)
        assertEquals("CASH", payments[0].paymentMethod)
        assertNull(payments[1].purchaseId)
        assertEquals(1_000L, payments[1].amount)
        assertEquals("WALLET", payments[1].paymentMethod)

        assertEquals(3_500L, suppliers.balance(supplierId))
    }

    @Test
    fun v3BackupWithoutSuppliersStillImports() = runBlocking {
        val supplierId = suppliers.add(SupplierDraft("المورد الأول", null, null, null)).value()
        val pepsi = products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 20, 0, true)).value()
        suppliers.createPurchase(
            PurchaseDraft(
                supplierId,
                listOf(PurchaseLineInput(pepsi, 1, 1_000)),
                paidMinor = 0,
                paidMethod = null,
                notes = null,
            ),
        ).value()

        // A genuine v3 file: no supplier sections, and a checksum over the v3 field
        // list — computed by production's own computeChecksum, so the forged file
        // hashes exactly like a real v3 export. The field list is the v3 format
        // contract (v2 fields plus customers, no supplier sections).
        val root = JSONObject(exportText())
        root.remove("suppliers")
        root.remove("supplier_purchases")
        root.remove("supplier_purchase_items")
        root.remove("supplier_payments")
        root.put("formatVersion", 3)
        root.remove("checksum")
        val v3Fields = listOf(
            "app", "formatVersion", "exportedAtWall", "settings", "stations", "customers",
            "sessions", "sessionPauses", "sessionItems", "products", "sales",
            "saleItems", "payments", "expenses", "dailyClosings", "operators", "auditEvents",
        )
        root.put("checksum", backup.computeChecksum(v3Fields.map { it to root.get(it) }.asSequence()))

        backup.importJson(root.toString()).value()
        // v3 predates suppliers: nothing was imported, and the tables stay empty
        // even though the shop had a supplier before the import.
        assertTrue(db.backupDao().allSuppliers().isEmpty())
        assertTrue(db.backupDao().allSupplierPurchases().isEmpty())
        assertTrue(db.backupDao().allSupplierPurchaseItems().isEmpty())
        assertTrue(db.backupDao().allSupplierPayments().isEmpty())
    }

    @Test
    fun truncatedBackupIsRejectedAndChangesNothing() = runBlocking {
        seedShop()
        val before = reportTotals()
        val json = exportText()
        assertEquals(
            FailReason.INVALID_BACKUP,
            backup.importJson(json.substring(0, json.length / 2)).failure(),
        )
        assertEquals(before, reportTotals())
        assertEquals(1, db.backupDao().allStations().size)
    }

    @Test
    fun importStreamRoundTrip() = runBlocking {
        seedShop()
        val before = reportTotals()
        val summary = backup.importStream(ByteArrayInputStream(exportText().toByteArray(Charsets.UTF_8))).value()
        assertEquals(1, summary.stations)
        assertEquals(before, reportTotals())
    }

    @Test
    fun oversizeImportFailsWithoutReadingTheWholeFile() = runBlocking {
        seedShop()
        val before = reportTotals()
        // Generates bytes on demand: the test never holds the oversize file in memory.
        val stream = GeneratingBytes(BackupRepository.MAX_BACKUP_BYTES + 1_000_000L)
        assertEquals(FailReason.INVALID_BACKUP, backup.importStream(stream).failure())
        // The reader stopped soon after the limit instead of consuming the whole stream.
        assertTrue(stream.bytesRead <= BackupRepository.MAX_BACKUP_BYTES + 8_192L)
        assertEquals(before, reportTotals())
        assertEquals(1, db.backupDao().allStations().size)
    }

    @Test
    fun validatorRejectsNegativeAmounts() = runBlocking {
        seedShop()
        // v1 documents carry no checksum, so these reach the validator itself.
        assertRejected { root ->
            root.asV1().getJSONArray("payments").getJSONObject(0).put("amountMinor", -1L)
        }
        assertRejected { root ->
            root.asV1().getJSONArray("expenses").getJSONObject(0).put("amountMinor", -500L)
        }
        assertRejected { root ->
            root.asV1().getJSONArray("stations").getJSONObject(0).put("hourlyRateMinor", -100L)
        }
        assertRejected { root ->
            root.asV1().getJSONObject("settings").put("minimumChargeMinor", -1L)
        }
    }

    @Test
    fun validatorRejectsDuplicateIds() = runBlocking {
        seedShop()
        assertRejected { root ->
            val payments = root.asV1().getJSONArray("payments")
            payments.getJSONObject(1).put("id", payments.getJSONObject(0).getLong("id"))
        }
        assertRejected { root ->
            val operators = root.asV1().getJSONArray("operators")
            operators.put(JSONObject(operators.getJSONObject(0).toString()))
        }
        assertRejected { root ->
            val audit = root.asV1().getJSONArray("auditEvents")
            audit.getJSONObject(1).put("id", audit.getJSONObject(0).getLong("id"))
        }
        assertRejected { root ->
            val expenses = root.asV1().getJSONArray("expenses")
            expenses.put(JSONObject(expenses.getJSONObject(0).toString()))
        }
    }

    @Test
    fun validatorRejectsDanglingOperatorReferences() = runBlocking {
        seedShop()
        assertRejected { root ->
            root.asV1().getJSONArray("payments").getJSONObject(0).put("operatorId", 999_999L)
        }
        assertRejected { root ->
            root.asV1().getJSONArray("expenses").getJSONObject(0).put("operatorId", 999_999L)
        }
        assertRejected { root ->
            root.asV1().getJSONArray("dailyClosings").getJSONObject(0).put("operatorId", 999_999L)
        }
        assertRejected { root ->
            root.asV1().getJSONArray("auditEvents").getJSONObject(0).put("operatorId", 999_999L)
        }
    }

    @Test
    fun validatorRejectsTipGreaterThanAmount() = runBlocking {
        seedShop()
        assertRejected { root ->
            val payment = root.asV1().getJSONArray("payments").getJSONObject(0)
            payment.put("tipMinor", payment.getLong("amountMinor") + 1L)
        }
    }

    @Test
    fun midRestoreFailureRollsEverythingBack() = runBlocking {
        seedShop()
        val before = reportTotals()
        val restoredBefore = db.auditDao().all().count { it.action == "BACKUP_RESTORED" }
        // Two closings for the same business day: ids are unique, so validation passes, but
        // the database unique index on businessDate aborts the insert mid-transaction.
        val root = JSONObject(exportText()).asV1()
        val closings = root.getJSONArray("dailyClosings")
        closings.put(JSONObject(closings.getJSONObject(0).toString()).put("id", 999L))
        assertEquals(FailReason.INVALID_BACKUP, backup.importJson(root.toString()).failure())
        // Nothing was wiped and no restore was recorded: the whole restore rolled back.
        assertEquals(before, reportTotals())
        assertEquals(1, db.backupDao().allDailyClosings().size)
        assertEquals(2, db.backupDao().allPayments().size)
        assertEquals(restoredBefore, db.auditDao().all().count { it.action == "BACKUP_RESTORED" })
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
        val root = JSONObject(exportText()).asV1()
        // Point the payment at a session that is not in the file.
        root.getJSONArray("payments").getJSONObject(0).put("sessionId", 999_999L)
        assertEquals(FailReason.INVALID_BACKUP, (backup.importJson(root.toString()) as Outcome.Fail).reason)
        assertEquals(2, db.backupDao().allPayments().size) // untouched
        assertEquals(1, db.backupDao().allStations().size)
    }

    @Test
    fun aBackupFromAnotherAppOrVersionIsRejected() = runBlocking {
        seedShop()
        val other = JSONObject(exportText()).put("formatVersion", 99)
        assertEquals(FailReason.INVALID_BACKUP, (backup.importJson(other.toString()) as Outcome.Fail).reason)
        assertEquals(1, db.backupDao().allStations().size)
    }

    /** An InputStream that yields [total] filler bytes without ever holding them in memory. */
    private class GeneratingBytes(private val total: Long) : InputStream() {
        private var emitted = 0L
        var bytesRead = 0L
            private set

        override fun read(): Int = if (emitted >= total) -1 else {
            emitted++
            bytesRead++
            'x'.code
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (emitted >= total) return -1
            val n = minOf(len.toLong(), total - emitted).toInt()
            b.fill('x'.code.toByte(), off, off + n)
            emitted += n
            bytesRead += n
            return n
        }
    }
}
