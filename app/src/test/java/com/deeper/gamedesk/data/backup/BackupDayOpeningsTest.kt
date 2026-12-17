package com.deeper.gamedesk.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.db.DayOpening
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.testutil.FakeTimeSource
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests: `day_openings` used to be missing from the file backup, so a restore silently
 * lost every opening float. Covers plain and encrypted files, a clean database, restoring over an
 * existing one, a pre-v6 file, tampering and bad content (which must leave the live data alone).
 */
@RunWith(RobolectricTestRunner::class)
class BackupDayOpeningsTest {

    private class Shop {
        val db: GameDeskDatabase = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            GameDeskDatabase::class.java,
        ).allowMainThreadQueries().build()
        val time = FakeTimeSource()
        val backup = BackupRepository(db, time, AuditLogger(db.auditDao(), time))
        suspend fun openings(): List<DayOpening> =
            db.backupDao().allDayOpenings().sortedBy { it.businessDate }
    }

    private lateinit var a: Shop
    private lateinit var b: Shop

    @Before
    fun setUp() {
        a = Shop()
        b = Shop()
    }

    @After
    fun tearDown() {
        a.db.close()
        b.db.close()
    }

    private suspend fun exportText(shop: Shop): String {
        val out = ByteArrayOutputStream()
        shop.backup.exportTo(out)
        return out.toString(Charsets.UTF_8.name())
    }

    private val v6Fields = listOf(
        "app", "formatVersion", "exportedAtWall", "settings", "stations", "customers",
        "suppliers", "supplier_purchases", "supplier_purchase_items", "supplier_payments",
        "staff", "roles", "rolePermissions", "staffPermissionOverrides",
        "sessions", "sessionPauses", "sessionItems", "products", "sales", "saleItems",
        "payments", "expenses", "dailyClosings", "dayOpenings", "operators", "auditEvents",
    )

    private fun JSONObject.rechecksum(shop: Shop, fields: List<String>): String {
        remove("checksum")
        put("checksum", shop.backup.computeChecksum(fields.map { it to get(it) }.asSequence()))
        return toString()
    }

    private suspend fun seed(shop: Shop, vararg rows: DayOpening) =
        rows.forEach { shop.db.dayOpeningDao().upsert(it) }

    private fun fail(outcome: Outcome<*>): FailReason {
        assertTrue("expected Fail but was $outcome", outcome is Outcome.Fail)
        return (outcome as Outcome.Fail).reason
    }

    @Test
    fun exportCarriesDayOpeningsInAChecksummedV6File(): Unit = runBlocking {
        seed(a, DayOpening("2026-12-01", 50_000, 111), DayOpening("2026-12-02", 75_000, 222))
        val root = JSONObject(exportText(a))
        assertEquals(6, root.getInt("formatVersion"))
        val rows = root.getJSONArray("dayOpenings")
        assertEquals(2, rows.length())
        assertEquals("2026-12-01", rows.getJSONObject(0).getString("businessDate"))
        assertEquals(75_000L, rows.getJSONObject(1).getLong("openingCashMinor"))
        // The file imports, so the checksum covers exactly the fields the reader expects.
        assertTrue(b.backup.importJson(root.toString()) is Outcome.Ok)
    }

    @Test
    fun restoreIntoACleanDatabaseBringsTheOpeningsBack(): Unit = runBlocking {
        seed(a, DayOpening("2026-12-01", 50_000, 111), DayOpening("2026-12-02", 75_000, 222))
        val json = exportText(a)
        assertTrue(b.backup.importJson(json) is Outcome.Ok)
        assertEquals(a.openings(), b.openings())
    }

    @Test
    fun restoreOverAnExistingDatabaseReplacesStaleOpenings(): Unit = runBlocking {
        seed(a, DayOpening("2026-12-02", 75_000, 222))
        // The target already has a stale float for another date and a different one for the same date.
        seed(b, DayOpening("2026-11-15", 10_000, 1), DayOpening("2026-12-02", 999, 2))
        assertTrue(b.backup.importJson(exportText(a)) is Outcome.Ok)
        assertEquals(listOf(DayOpening("2026-12-02", 75_000, 222)), b.openings())
    }

    @Test
    fun encryptedBackupRoundTripKeepsTheOpenings(): Unit = runBlocking {
        seed(a, DayOpening("2026-12-01", 50_000, 111))
        val out = ByteArrayOutputStream()
        assertTrue(a.backup.exportEncryptedTo(out, "كلمة-سر-قوية-123".toCharArray()) is Outcome.Ok)
        assertTrue(
            b.backup.importEncrypted(out.toByteArray(), "كلمة-سر-قوية-123".toCharArray()) is Outcome.Ok,
        )
        assertEquals(a.openings(), b.openings())
    }

    @Test
    fun aV5FileWithoutOpeningsStillImportsAndLeavesNoStaleOpenings(): Unit = runBlocking {
        val root = JSONObject(exportText(a))
        root.put("formatVersion", 5)
        root.remove("dayOpenings")
        val v5 = root.rechecksum(a, v6Fields - "dayOpenings")
        seed(b, DayOpening("2026-11-15", 10_000, 1))
        assertTrue(b.backup.importJson(v5) is Outcome.Ok)
        assertEquals(emptyList<DayOpening>(), b.openings())
    }

    @Test
    fun tamperedOpeningsAreRejectedAndTheLiveDataIsUntouched(): Unit = runBlocking {
        seed(a, DayOpening("2026-12-01", 50_000, 111))
        val root = JSONObject(exportText(a))
        root.getJSONArray("dayOpenings").getJSONObject(0).put("openingCashMinor", 1)
        seed(b, DayOpening("2026-11-15", 10_000, 1))
        assertEquals(FailReason.INVALID_BACKUP, fail(b.backup.importJson(root.toString())))
        assertEquals(listOf(DayOpening("2026-11-15", 10_000, 1)), b.openings())
    }

    private suspend fun assertRejectedWith(rows: JSONArray) {
        seed(a, DayOpening("2026-12-01", 50_000, 111))
        val root = JSONObject(exportText(a))
        root.put("dayOpenings", rows)
        val text = root.rechecksum(a, v6Fields)
        seed(b, DayOpening("2026-11-15", 10_000, 1))
        assertEquals(FailReason.INVALID_BACKUP, fail(b.backup.importJson(text)))
        // A refused restore leaves the existing database exactly as it was.
        assertEquals(listOf(DayOpening("2026-11-15", 10_000, 1)), b.openings())
    }

    private fun row(date: String, cash: Long) = JSONObject()
        .put("businessDate", date).put("openingCashMinor", cash).put("recordedAtWall", 5L)

    @Test
    fun negativeFloatIsRejectedBeforeTouchingTheDatabase(): Unit = runBlocking {
        assertRejectedWith(JSONArray().put(row("2026-12-01", -1)))
    }

    @Test
    fun duplicateDateIsRejectedBeforeTouchingTheDatabase(): Unit = runBlocking {
        assertRejectedWith(JSONArray().put(row("2026-12-01", 1)).put(row("2026-12-01", 2)))
    }

    @Test
    fun malformedDateIsRejectedBeforeTouchingTheDatabase(): Unit = runBlocking {
        assertRejectedWith(JSONArray().put(row("not-a-date", 1)))
    }
}
