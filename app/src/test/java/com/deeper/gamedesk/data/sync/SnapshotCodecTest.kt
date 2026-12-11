package com.deeper.gamedesk.data.sync

import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.data.db.AuditEvent
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.data.db.DailyClosing
import com.deeper.gamedesk.data.db.Expense
import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.db.Operator
import com.deeper.gamedesk.data.db.Payment
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.db.Role
import com.deeper.gamedesk.data.db.Sale
import com.deeper.gamedesk.data.db.SaleItem
import com.deeper.gamedesk.data.db.SaleStatus
import com.deeper.gamedesk.data.db.Session
import com.deeper.gamedesk.data.db.Staff
import com.deeper.gamedesk.data.db.StaffPermissionOverride
import com.deeper.gamedesk.data.db.StaffSession
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.data.db.SupplierPayment
import com.deeper.gamedesk.data.db.SupplierPurchase
import com.deeper.gamedesk.data.db.SupplierPurchaseItem
import com.deeper.gamedesk.data.db.SyncState
import com.deeper.gamedesk.data.repo.SupplierRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SnapshotCodecTest {

    private lateinit var primary: SyncDevice
    private lateinit var mirror: SyncDevice

    private val t = 1_800_000_000_000L

    @Before
    fun setUp() {
        primary = SyncDevice()
        mirror = SyncDevice()
    }

    @After
    fun tearDown() {
        primary.close()
        mirror.close()
    }

    private suspend fun seedPrimary(stockQty: Int = 5) {
        val dao = primary.db.backupDao()
        dao.insertStations(
            listOf(
                Station(
                    1, 1, "PS5-1", StationType.PS5, 5000, null, null,
                    StationStatus.AVAILABLE, false, null, t,
                ),
            ),
        )
        dao.insertProducts(
            listOf(Product(1, "pepsi", "drinks", 1000, 600, stockQty, 2, true, true)),
        )
        dao.insertCustomers(listOf(Customer(1, "أحمد", "01001234567", null, 250, true, t)))
        dao.insertSuppliers(listOf(Supplier(1, "مورد", null, null, null, false, t, t)))
        dao.insertSupplierPurchases(
            listOf(SupplierPurchase(1, 1, 10_000, 4_000, t, null, t)),
        )
        dao.insertSupplierPurchaseItems(
            listOf(SupplierPurchaseItem(1, 1, 1, "pepsi", 10, 1000, 10_000)),
        )
        dao.insertSupplierPayments(
            listOf(SupplierPayment(1, 1, 1, 4_000, "CASH", t, null, t)),
        )
        dao.insertSessions(
            listOf(
                Session(
                    id = 1, stationId = 1, customerName = "أحمد", customerId = 1,
                    status = SessionStatus.COMPLETED, hourlyRateMinor = 5000,
                    roundingPolicy = RoundingPolicy.PER_MINUTE_NEAREST,
                    minimumChargeMinor = 0, startedAtWall = t,
                    accumulatedMillis = 3_600_000, endedAtWall = t + 3_600_000,
                    playChargeMinor = 5000, totalMinor = 5000,
                ),
            ),
        )
        dao.insertSales(
            listOf(Sale(1, t, "أحمد", 1, SaleStatus.COMPLETED, 0, 1000, null, null, "key-1")),
        )
        dao.insertSaleItems(listOf(SaleItem(1, 1, 1, "pepsi", 1000, 600, 1, 1)))
        dao.insertPayments(
            listOf(
                Payment(1, null, 1, 1000, 0, PaymentMethod.CASH, t, null, "pay-1", null, null),
                Payment(2, 1, null, 5000, 0, PaymentMethod.CASH, t, null, "pay-2", null, null),
            ),
        )
        dao.insertExpenses(
            listOf(Expense(1, ExpenseCategory.RENT, 50_000, null, t, null, null)),
        )
        dao.insertDailyClosings(
            listOf(
                DailyClosing(
                    1, "2026-12-11", t, 5000, 1000, 6000, 6000, 6000,
                    50_000, 0, 1, 6000, 6000, 0, null, null,
                ),
            ),
        )
        dao.insertOperators(listOf(Operator(1, "owner", Role.OWNER, "pin-hash", "pin-salt", true)))
        dao.insertStaff(
            listOf(
                Staff(
                    id = 1, name = "المالك", phone = "01001234567",
                    normalizedPhone = "01001234567", roleId = 1,
                    credentialSalt = byteArrayOf(1, 2, 3),
                    credentialHash = byteArrayOf(4, 5, 6),
                    credentialVersion = 1, isActive = true,
                    createdAt = t, updatedAt = t,
                ),
            ),
        )
        dao.insertAuditEvents(
            listOf(AuditEvent(1, t, null, "SESSION_FINISHED", "session", 1, "total=5000", 1)),
        )
    }

    private suspend fun configureMirrorState() {
        mirror.db.syncStateDao().insert(
            SyncState(
                deviceId = "mirror-device", deviceLabel = "mirror",
                authorityRole = "MIRROR", syncEnabled = true, createdAt = t,
            ),
        )
    }

    private suspend fun applyFromPrimary(generation: Long = 1): JSONObject {
        val tables = SnapshotCodec.readTables(primary.db)
        val data = SnapshotCodec.parseTables(tables)
        SnapshotCodec.applySnapshot(
            mirror.db, data, generation, SnapshotCodec.divergenceHash(tables), t,
            peerDeviceId = "primary-device",
        )
        return tables
    }

    @Test
    fun applyPreservesRecordsAttributionAndBalances(): Unit = runBlocking {
        seedPrimary()
        configureMirrorState()
        applyFromPrimary()

        val dao = mirror.db.backupDao()
        assertEquals(1, dao.allSales().size)
        assertEquals(1L, dao.allSales().single().id)
        assertEquals(5, dao.allProducts().single().stockQty)
        assertEquals(250, dao.allCustomers().single().points)
        assertEquals(2, dao.allPayments().size)
        assertEquals(6000L, dao.allDailyClosings().single().collectedCashMinor)
        // Staff attribution and audit history survive exactly.
        val staff = dao.allStaff().single()
        assertEquals("المالك", staff.name)
        assertEquals(0, staff.credentialVersion)
        assertEquals(0, staff.credentialHash.size)
        val audit = dao.allAuditEvents().single()
        assertEquals(1L, audit.id)
        assertEquals(1L, audit.actorStaffId)
        assertEquals("SESSION_FINISHED", audit.action)
        // Operator PIN material never crosses.
        assertEquals(null, dao.allOperators().single().pinHash)
        // Supplier balance from existing calculation: 10000 purchases - 4000 payments.
        val suppliers = SupplierRepository(mirror.db, mirror.time, mirror.audit)
        assertEquals(6_000L, suppliers.balance(1))
        // Generation/hash recorded in the same transaction.
        val state = mirror.db.syncStateDao().get()!!
        assertEquals(1L, state.generation)
        assertEquals(t, state.lastSuccessfulSyncAt)
    }

    @Test
    fun snapshotBytesContainNoSecretsOrLocalTables(): Unit = runBlocking {
        seedPrimary()
        val tables = SnapshotCodec.readTables(primary.db)
        val text = SyncCrypto.canonicalJson(tables)
        for (forbidden in listOf(
            "credentialSalt", "credentialHash", "credentialVersion",
            "pinHash", "pinSalt", "shop_settings", "role_permissions",
            "staff_permission_overrides", "staff_sessions", "sync_state", "sync_peer",
        )) {
            assertFalse("snapshot leaked $forbidden", text.contains(forbidden))
        }
        for (allowed in SnapshotCodec.ALLOWLIST) {
            assertTrue("missing $allowed", tables.has(allowed))
        }
    }

    @Test
    fun reapplySameSnapshotIsIdempotentNoDuplicates(): Unit = runBlocking {
        seedPrimary()
        configureMirrorState()
        val tables = applyFromPrimary(generation = 3)
        // Same generation + same hash decides NO_OP before any apply.
        val state = mirror.db.syncStateDao().get()!!
        assertEquals(
            SnapshotCodec.GenerationDecision.NO_OP,
            SnapshotCodec.generationDecision(
                state.generation, state.lastSnapshotHash, 3,
                SnapshotCodec.divergenceHash(tables),
            ),
        )
        // Even a forced re-apply replaces rather than duplicates.
        applyFromPrimary(generation = 3)
        val dao = mirror.db.backupDao()
        assertEquals(1, dao.allSales().size)
        assertEquals(2, dao.allPayments().size)
        assertEquals(1, dao.allDailyClosings().size)
        assertEquals(5, dao.allProducts().single().stockQty)
    }

    @Test
    fun generationRulesRejectOlderAndSameGenerationDifferentHash() {
        assertEquals(
            SnapshotCodec.GenerationDecision.REJECT_OLDER,
            SnapshotCodec.generationDecision(5, "hash-a", 4, "hash-a"),
        )
        assertEquals(
            SnapshotCodec.GenerationDecision.INTEGRITY_CONFLICT,
            SnapshotCodec.generationDecision(5, "hash-a", 5, "hash-b"),
        )
        assertEquals(
            SnapshotCodec.GenerationDecision.APPLY,
            SnapshotCodec.generationDecision(5, "hash-a", 6, "hash-b"),
        )
    }

    @Test
    fun stockAndClosingsReplacedNeverSummed(): Unit = runBlocking {
        seedPrimary(stockQty = 5)
        configureMirrorState()
        applyFromPrimary(generation = 1)
        // Primary sells down to 2; next snapshot replaces, never adds.
        primary.db.productDao().update(
            Product(1, "pepsi", "drinks", 1000, 600, 2, 2, true, true),
        )
        applyFromPrimary(generation = 2)
        assertEquals(2, mirror.db.backupDao().allProducts().single().stockQty)
        assertEquals(1, mirror.db.backupDao().allDailyClosings().size)
        assertEquals(
            6000L,
            mirror.db.backupDao().allDailyClosings().single().expectedCashMinor,
        )
    }

    @Test
    fun invalidSnapshotRollsBackCompletely(): Unit = runBlocking {
        seedPrimary()
        configureMirrorState()
        applyFromPrimary(generation = 1)
        val tables = SnapshotCodec.readTables(primary.db)
        // Corrupt a foreign key: sale item points at a missing sale.
        tables.getJSONArray("sale_items").getJSONObject(0).put("saleId", 999)
        assertThrows(SyncException::class.java) { SnapshotCodec.parseTables(tables) }
        // Previous dataset intact.
        assertEquals(1, mirror.db.backupDao().allSales().size)
        assertEquals(1L, mirror.db.syncStateDao().get()!!.generation)
    }

    @Test
    fun localTablesAndOverridesPreservedAcrossApply(): Unit = runBlocking {
        seedPrimary()
        configureMirrorState()
        applyFromPrimary(generation = 1)
        // Mirror-local authorization state for the surviving staff member.
        mirror.db.staffPermissionOverrideDao().upsert(
            StaffPermissionOverride(1, "VIEW_REPORTS", true),
        )
        mirror.db.staffSessionDao().insert(
            StaffSession(0, 1, t, t, null, null),
        )
        val rolesBefore = mirror.db.backupDao().allRoles().size
        val permissionsBefore = mirror.db.backupDao().allRolePermissions().size
        applyFromPrimary(generation = 2)
        assertEquals(rolesBefore, mirror.db.backupDao().allRoles().size)
        assertEquals(permissionsBefore, mirror.db.backupDao().allRolePermissions().size)
        assertEquals(1, mirror.db.staffPermissionOverrideDao().all().size)
        assertEquals(1, mirror.db.staffSessionDao().all().size)
        assertEquals("mirror-device", mirror.db.syncStateDao().get()!!.deviceId)
    }

    @Test
    fun divergenceDetectedAfterLocalChange(): Unit = runBlocking {
        seedPrimary()
        configureMirrorState()
        applyFromPrimary(generation = 1)
        val state = mirror.db.syncStateDao().get()!!
        assertFalse(mirror.sync.hasDiverged(state))
        // Simulate a local business change on the mirror.
        mirror.db.productDao().update(
            Product(1, "pepsi", "drinks", 1000, 600, 99, 2, true, true),
        )
        assertTrue(mirror.sync.hasDiverged(state))
    }

    @Test
    fun excludedSectionInSnapshotRejected(): Unit = runBlocking {
        seedPrimary()
        val tables = SnapshotCodec.readTables(primary.db)
        tables.put("shop_settings", org.json.JSONArray())
        val error = assertThrows(SyncException::class.java) {
            SnapshotCodec.parseTables(tables)
        }
        assertEquals(SyncError.INTEGRITY, error.error)
    }
}
