package com.deeper.gamedesk.data.migration

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.testing.MigrationTestHelper
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.MIGRATION_1_2
import com.deeper.gamedesk.data.db.MIGRATION_2_3
import com.deeper.gamedesk.data.db.MIGRATION_3_4
import com.deeper.gamedesk.data.db.MIGRATION_4_5
import com.deeper.gamedesk.data.db.MIGRATION_5_6
import com.deeper.gamedesk.data.db.MIGRATION_6_7
import com.deeper.gamedesk.data.db.MIGRATION_7_8
import com.deeper.gamedesk.data.db.MIGRATION_8_9
import com.deeper.gamedesk.data.db.MIGRATION_9_10
import com.deeper.gamedesk.data.db.MIGRATION_10_11
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Room migration tests, one per supported upgrade path, on real SQLite.
 *
 * The schemas these tests migrate *from* live in `app/schemas/` — the Room
 * export directory, committed with 1.json–10.json. They reach the tests through
 * the debug source set: `app/build.gradle.kts` merges `app/schemas/` into the
 * debug assets, so `MigrationTestHelper` finds them at
 * `<dbClass>/<version>.json` with no "schemas/" prefix. They must NOT live in
 * `app/src/test/assets/` — under Robolectric the test source set's assets are
 * not exposed through the instrumentation context, so `MigrationTestHelper`
 * throws FileNotFoundException for every `createDatabase` call — and they must
 * NOT be duplicated under `app/src/main/assets/schemas/` either (that extra
 * "schemas/" level is exactly what made the helper look in the wrong place).
 * Identity hashes: 6.json carries the true v6 hash (df24d937549335cf60bbd86d3eeb9bf2,
 * from a fresh Room build of the v6 entities). 5.json's hash is also genuine — it
 * matches the hash in the generated v5 GameDeskDatabase_Impl. 1.json–4.json still
 * carry the v5 hash as a placeholder: their true hashes cannot be recovered without
 * a Room re-export of those entity versions, and they are inert — only the target
 * schema's hash is ever stored in room_master_table and checked on reopen. 7.json
 * carries the true v7 hash (2907878188790cc169eb82e3bc8efac9, from the first Room
 * build of the v7 entities — the value the temporary IdentityHashProbeTest printed
 * before it was deleted). 8.json carries the true v8 hash
 * (8438b5ee488cd3d148b2dc95b663dceb, corroborated by the probe and Room's
 * expected hash). 9.json carries the true v9 hash
 * (5139b7cc0c660cda9c807c6c4eb5cd86). 10.json carries the true v10 hash
 * (67c6823e921a8e5da569ede180a880b7, Room's expected hash from the first
 * build of the v10 entities). The fixtures must still match the real old schemas, which is what these
 * tests verify.
 *
 * Every test owns its database file (created, migrated, asserted, deleted); no wall
 * clock is used — all timestamps are fixed constants.
 */
@RunWith(RobolectricTestRunner::class)
class GameDeskMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        GameDeskDatabase::class.java,
    )

    @After
    fun tearDown() {
        ApplicationProvider.getApplicationContext<Context>().deleteDatabase(DB_NAME)
    }

    // ---- M-1: v1 -> v2 -----------------------------------------------------------

    @Test
    fun v1ToV2_sessionsGainPlannedColumnsWithNullAndFalse() {
        val db = helper.createDatabase(DB_NAME, 1)
        seedStation(db)
        seedSessionV1(db, id = 1, status = "RUNNING", total = null)
        seedSessionV1(db, id = 2, status = "COMPLETED", total = 500)
        db.close()

        helper.runMigrationsAndValidate(DB_NAME, 2, true, MIGRATION_1_2).use { migrated ->
            assertEquals(2L, migrated.count("sessions"))
            assertNull(migrated.longValue("SELECT plannedMillis FROM sessions WHERE id = 1"))
            assertEquals(0L, migrated.longValue("SELECT autoStop FROM sessions WHERE id = 1"))
            assertNull(migrated.longValue("SELECT plannedMillis FROM sessions WHERE id = 2"))
            assertEquals(0L, migrated.longValue("SELECT autoStop FROM sessions WHERE id = 2"))
            assertEquals(500L, migrated.longValue("SELECT totalMinor FROM sessions WHERE id = 2"))
            assertEquals(3000L, migrated.longValue("SELECT hourlyRateMinor FROM sessions WHERE id = 1"))
        }
    }

    // ---- M-2: v2 -> v3 -----------------------------------------------------------

    @Test
    fun v2ToV3_paymentsGainTipZeroAndKeepTheirAmounts() {
        val db = helper.createDatabase(DB_NAME, 2)
        seedStation(db)
        seedSessionV2(db, id = 1, status = "COMPLETED", total = 500)
        seedPaymentV2(db, id = 1, sessionId = 1, amount = 500, paidAtWall = T + 1)
        db.close()

        helper.runMigrationsAndValidate(DB_NAME, 3, true, MIGRATION_2_3).use { migrated ->
            assertEquals(0L, migrated.longValue("SELECT tipMinor FROM payments WHERE id = 1"))
            assertEquals(500L, migrated.longValue("SELECT amountMinor FROM payments WHERE id = 1"))
        }
    }

    // ---- M-3: v3 -> v4, the overpayment repair ------------------------------------

    @Test
    fun v3ToV4_exactPaymentIsUnchanged() {
        val migrated = migrateV3ToV4(total = 500, payments = listOf(PaymentSeed(500, 0, T + 1)))
        migrated.use {
            assertEquals(500L, it.longValue("SELECT amountMinor FROM payments WHERE id = 1"))
        }
    }

    @Test
    fun v3ToV4_overpaymentWithReturnedChangeIsCappedAtTotal() {
        // Pre-v4 the handed amount was stored whole; the 200 returned as change is dropped.
        val migrated = migrateV3ToV4(total = 500, payments = listOf(PaymentSeed(700, 0, T + 1)))
        migrated.use {
            assertEquals(500L, it.longValue("SELECT amountMinor FROM payments WHERE id = 1"))
            assertEquals(0L, it.longValue("SELECT tipMinor FROM payments WHERE id = 1"))
        }
    }

    @Test
    fun v3ToV4_overpaymentKeptAsTipIsUnchanged() {
        // The customer left the excess as a tip: the repair must not eat tips.
        val migrated = migrateV3ToV4(total = 500, payments = listOf(PaymentSeed(700, 200, T + 1)))
        migrated.use {
            assertEquals(700L, it.longValue("SELECT amountMinor FROM payments WHERE id = 1"))
            assertEquals(200L, it.longValue("SELECT tipMinor FROM payments WHERE id = 1"))
        }
    }

    @Test
    fun v3ToV4_multiplePaymentsAreRepairedInPaidOrder() {
        val migrated = migrateV3ToV4(
            total = 500,
            payments = listOf(PaymentSeed(300, 0, T + 1), PaymentSeed(400, 0, T + 2)),
        )
        migrated.use {
            assertEquals(300L, it.longValue("SELECT amountMinor FROM payments WHERE id = 1"))
            assertEquals(200L, it.longValue("SELECT amountMinor FROM payments WHERE id = 2"))
            assertEquals(500L, it.longValue("SELECT SUM(amountMinor - tipMinor) FROM payments WHERE sessionId = 1 AND voidedAtWall IS NULL"))
        }
    }

    @Test
    fun v3ToV4_voidedPaymentIsIgnoredByTheRepair() {
        val migrated = migrateV3ToV4(
            total = 500,
            payments = listOf(
                PaymentSeed(700, 0, T + 1, voidedAtWall = T + 5),
                PaymentSeed(300, 0, T + 2),
            ),
        )
        migrated.use {
            assertEquals(700L, it.longValue("SELECT amountMinor FROM payments WHERE id = 1"))
            assertEquals(300L, it.longValue("SELECT amountMinor FROM payments WHERE id = 2"))
        }
    }

    @Test
    fun v3ToV4_partialPaymentsBelowTotalAreUnchanged() {
        val migrated = migrateV3ToV4(
            total = 500,
            payments = listOf(PaymentSeed(200, 0, T + 1), PaymentSeed(200, 0, T + 2)),
        )
        migrated.use {
            assertEquals(200L, it.longValue("SELECT amountMinor FROM payments WHERE id = 1"))
            assertEquals(200L, it.longValue("SELECT amountMinor FROM payments WHERE id = 2"))
        }
    }

    @Test
    fun v3ToV4_sessionWithoutTotalLeavesPaymentsUntouched() {
        // An unfinished session cannot have payments through the normal path, but a row
        // inserted directly must not crash the repair — it is simply skipped.
        val db = helper.createDatabase(DB_NAME, 3)
        seedStation(db)
        seedSessionV2(db, id = 1, status = "RUNNING", total = null)
        seedPaymentV3(db, id = 1, sessionId = 1, amount = 700, tip = 0, paidAtWall = T + 1)
        db.close()

        helper.runMigrationsAndValidate(DB_NAME, 4, true, MIGRATION_3_4).use { migrated ->
            assertEquals(700L, migrated.longValue("SELECT amountMinor FROM payments WHERE id = 1"))
        }
    }

    // ---- M-4: v4 -> v5 -----------------------------------------------------------

    @Test
    fun v4ToV5_settingsGainNullDefaultsAndKeepTheirValues() {
        val db = helper.createDatabase(DB_NAME, 4)
        db.execSQL(
            "INSERT INTO shop_settings (id, shopName, currencySymbol, roundingPolicy, minimumChargeMinor, logoUri, darkTheme, pinHash, pinSalt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "shop", "", "PER_MINUTE_NEAREST", 0, null, 1, null, null),
        )
        db.close()

        helper.runMigrationsAndValidate(DB_NAME, 5, true, MIGRATION_4_5).use { migrated ->
            assertNull(migrated.longValue("SELECT defaultHourlyRateMinor FROM shop_settings WHERE id = 1"))
            assertNull(migrated.stringValue("SELECT enabledPaymentMethods FROM shop_settings WHERE id = 1"))
            assertEquals("shop", migrated.stringValue("SELECT shopName FROM shop_settings WHERE id = 1"))
        }
    }

    // ---- M-5: v1 -> v10, the full chain --------------------------------------------

    @Test
    fun v1ToV10_chainedMigrationKeepsEveryRow() {
        val db = helper.createDatabase(DB_NAME, 1)
        seedV1Everywhere(db)
        db.close()

        helper.runMigrationsAndValidate(
            DB_NAME, 10, true,
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10,
        ).use { migrated ->
            // M-6/M-7 invariants: row counts unchanged by the chain (the v3->v4 repair rewrites
            // values, never rows), and the repair ran: 700 handed on a 500 bill becomes 500.
            assertEquals(1L, migrated.count("shop_settings"))
            assertEquals(1L, migrated.count("stations"))
            assertEquals(0L, migrated.count("customers"))
            assertEquals(0L, migrated.count("suppliers"))
            assertEquals(0L, migrated.count("supplier_purchases"))
            assertEquals(0L, migrated.count("supplier_purchase_items"))
            assertEquals(0L, migrated.count("supplier_payments"))
            assertEquals(1L, migrated.count("sessions"))
            assertEquals(1L, migrated.count("session_pauses"))
            assertEquals(1L, migrated.count("products"))
            assertEquals(1L, migrated.count("session_items"))
            assertEquals(1L, migrated.count("sales"))
            assertEquals(1L, migrated.count("sale_items"))
            assertEquals(1L, migrated.count("payments"))
            assertEquals(1L, migrated.count("expenses"))
            assertEquals(1L, migrated.count("daily_closings"))
            assertEquals(1L, migrated.count("operators"))
            assertEquals(1L, migrated.count("audit_events"))
            // Staff accounts arrive seeded but empty of people, in legacy mode.
            assertEquals(3L, migrated.count("roles"))
            assertEquals(39L, migrated.count("role_permissions"))
            assertEquals(0L, migrated.count("staff"))
            assertEquals(0L, migrated.count("staff_sessions"))
            assertEquals(0L, migrated.count("staff_permission_overrides"))
            assertEquals(
                "LEGACY_PIN",
                migrated.stringValue("SELECT authenticationMode FROM shop_settings WHERE id = 1"),
            )
            assertNull(migrated.longValue("SELECT actorStaffId FROM audit_events WHERE id = 1"))
            // Sync arrives unconfigured: no identity, no peers.
            assertEquals(0L, migrated.count("sync_state"))
            assertEquals(0L, migrated.count("sync_peer"))
            assertEquals(500L, migrated.longValue("SELECT amountMinor FROM payments WHERE id = 1"))
            assertEquals(0L, migrated.longValue("SELECT autoStop FROM sessions WHERE id = 1"))
            assertNull(migrated.longValue("SELECT defaultHourlyRateMinor FROM shop_settings WHERE id = 1"))
            assertEquals(2L, migrated.longValue("SELECT stockTakenQty FROM session_items WHERE id = 1"))
            assertEquals(2L, migrated.longValue("SELECT stockTakenQty FROM sale_items WHERE id = 1"))
            assertNull(migrated.stringValue("SELECT idempotencyKey FROM sales WHERE id = 1"))
            // Pre-v7 rows are walk-ins: their customerId is NULL, never invented.
            assertNull(migrated.longValue("SELECT customerId FROM sessions WHERE id = 1"))
            assertNull(migrated.longValue("SELECT customerId FROM sales WHERE id = 1"))
            // MIGRATION_5_6 rebuilds payments without the DEFAULT 0 that
            // MIGRATION_2_3 had to use for the ADD COLUMN, so the migrated table
            // matches the v6 entities exactly (no default on tipMinor).
            val (tipType, tipNotNull, tipDefault) = migrated.columnInfo("payments", "tipMinor")
            assertEquals("INTEGER", tipType)
            assertEquals(1, tipNotNull)
            assertNull(tipDefault)
        }

        // The migrated file opens through the real database builder afterwards.
        val reopened = openMigrated()
        reopened.openHelper.writableDatabase.use { sqlite ->
            assertEquals(2000L, sqlite.longValue("SELECT totalMinor FROM sales WHERE id = 1"))
            assertEquals(500L, sqlite.longValue("SELECT amountMinor FROM payments WHERE id = 1"))
        }
        reopened.close()
    }

    // ---- v5 -> v6 -----------------------------------------------------------------

    @Test
    fun v5ToV6_backfillsStockTakenFromCurrentTrackStockFlag() {
        val db = helper.createDatabase(DB_NAME, 5)
        seedStation(db)
        seedSessionV2(db, id = 1, status = "RUNNING", total = null)
        db.execSQL(
            "INSERT INTO products (id, name, category, priceMinor, costMinor, stockQty, lowStockThreshold, trackStock, active) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "pepsi", "drinks", 1000, null, 10, 0, 1, 1),
        )
        db.execSQL(
            "INSERT INTO products (id, name, category, priceMinor, costMinor, stockQty, lowStockThreshold, trackStock, active) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(2, "chips", "snacks", 500, null, 20, 0, 0, 1),
        )
        // Live line on a tracked product: backfilled with its quantity.
        seedSessionItemV5(db, id = 1, sessionId = 1, productId = 1, quantity = 2, voidedAtWall = null)
        // Live line on an untracked product: nothing was ever taken.
        seedSessionItemV5(db, id = 2, sessionId = 1, productId = 2, quantity = 3, voidedAtWall = null)
        // Voided line: inert (its stock was already returned, or the void stands).
        seedSessionItemV5(db, id = 3, sessionId = 1, productId = 1, quantity = 1, voidedAtWall = T + 9)
        db.execSQL(
            "INSERT INTO sales (id, createdAtWall, customerName, status, discountMinor, totalMinor, note, voidedAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, T, null, "COMPLETED", 0, 2000, null, null),
        )
        db.execSQL(
            "INSERT INTO sales (id, createdAtWall, customerName, status, discountMinor, totalMinor, note, voidedAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(2, T, null, "VOIDED", 0, 1000, null, T + 9),
        )
        seedSaleItemV5(db, id = 1, saleId = 1, productId = 1, quantity = 2)
        seedSaleItemV5(db, id = 2, saleId = 2, productId = 1, quantity = 1)
        db.close()

        helper.runMigrationsAndValidate(DB_NAME, 6, true, MIGRATION_5_6).use { migrated ->
            assertEquals(2L, migrated.longValue("SELECT stockTakenQty FROM session_items WHERE id = 1"))
            assertEquals(0L, migrated.longValue("SELECT stockTakenQty FROM session_items WHERE id = 2"))
            assertEquals(0L, migrated.longValue("SELECT stockTakenQty FROM session_items WHERE id = 3"))
            assertEquals(2L, migrated.longValue("SELECT stockTakenQty FROM sale_items WHERE id = 1"))
            assertEquals(0L, migrated.longValue("SELECT stockTakenQty FROM sale_items WHERE id = 2"))
            // The new columns are NOT NULL with a 0 default, as the entities declare.
            val (type, notNull, dflt) = migrated.columnInfo("session_items", "stockTakenQty")
            assertEquals("INTEGER", type)
            assertEquals(1, notNull)
            assertEquals("0", dflt)
        }
    }

    @Test
    fun v5ToV6_salesGainNullableIdempotencyKeyAndUniqueIndex() {
        val db = helper.createDatabase(DB_NAME, 5)
        db.execSQL(
            "INSERT INTO sales (id, createdAtWall, customerName, status, discountMinor, totalMinor, note, voidedAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, T, null, "COMPLETED", 0, 2000, null, null),
        )
        db.execSQL(
            "INSERT INTO sales (id, createdAtWall, customerName, status, discountMinor, totalMinor, note, voidedAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(2, T, null, "COMPLETED", 0, 1000, null, null),
        )
        db.close()

        helper.runMigrationsAndValidate(DB_NAME, 6, true, MIGRATION_5_6).use { migrated ->
            // Pre-v6 sales never recorded a key: backfilled NULL, never invented.
            assertNull(migrated.stringValue("SELECT idempotencyKey FROM sales WHERE id = 1"))
            assertNull(migrated.stringValue("SELECT idempotencyKey FROM sales WHERE id = 2"))
            val indexSql = migrated.stringValue(
                "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'index_sales_idempotencyKey'",
            )
            assertTrue(indexSql != null && indexSql.contains("UNIQUE"))
            // The unique index rejects a duplicate non-null key …
            migrated.execSQL("UPDATE sales SET idempotencyKey = 'sale-key-1' WHERE id = 1")
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL("UPDATE sales SET idempotencyKey = 'sale-key-1' WHERE id = 2")
            }
            // … but many NULLs are fine (that is how every pre-v6 sale coexists).
            assertEquals(2L, migrated.count("sales"))
        }
    }

    // ---- v6 -> v7 -----------------------------------------------------------------

    @Test
    fun v6ToV7_customersTableAndCustomerIds() {
        val db = helper.createDatabase(DB_NAME, 6)
        seedStation(db)
        seedSessionV2(db, id = 1, status = "COMPLETED", total = 500)
        db.execSQL(
            "INSERT INTO sales (id, createdAtWall, customerName, status, discountMinor, totalMinor, note, voidedAtWall, idempotencyKey) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, T, null, "COMPLETED", 0, 2000, null, null, null),
        )
        db.close()

        helper.runMigrationsAndValidate(DB_NAME, 7, true, MIGRATION_6_7).use { migrated ->
            // The customers table is new and empty; pre-v7 sessions and sales are walk-ins.
            assertEquals(0L, migrated.count("customers"))
            assertNull(migrated.longValue("SELECT customerId FROM sessions WHERE id = 1"))
            assertNull(migrated.longValue("SELECT customerId FROM sales WHERE id = 1"))
            // The new columns are nullable, as the entities declare.
            val (type, notNull, dflt) = migrated.columnInfo("sessions", "customerId")
            assertEquals("INTEGER", type)
            assertEquals(0, notNull)
            assertNull(dflt)
            // The new indices exist.
            assertTrue(
                migrated.stringValue(
                    "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'index_customers_active'",
                ) != null,
            )
            assertTrue(
                migrated.stringValue(
                    "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'index_sessions_customerId'",
                ) != null,
            )
            assertTrue(
                migrated.stringValue(
                    "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'index_sales_customerId'",
                ) != null,
            )
            // A customer can be inserted and linked from a session and a sale.
            migrated.execSQL(
                "INSERT INTO customers (id, name, phone, note, points, active, createdAtWall) VALUES (?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(1, "أحمد", "0100", null, 12, 1, T),
            )
            migrated.execSQL("UPDATE sessions SET customerId = 1 WHERE id = 1")
            migrated.execSQL("UPDATE sales SET customerId = 1 WHERE id = 1")
            assertEquals(1L, migrated.longValue("SELECT customerId FROM sessions WHERE id = 1"))
            assertEquals(1L, migrated.longValue("SELECT customerId FROM sales WHERE id = 1"))
            assertEquals(12L, migrated.longValue("SELECT points FROM customers WHERE id = 1"))
        }
    }

    // ---- v7 -> v8 -----------------------------------------------------------------

    @Test
    fun v7ToV8_supplierTablesAndForeignKeys() {
        val db = helper.createDatabase(DB_NAME, 7)
        seedStation(db)
        db.execSQL(
            "INSERT INTO products (id, name, category, priceMinor, costMinor, stockQty, lowStockThreshold, trackStock, active) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "pepsi", "drinks", 1000, null, 10, 0, 1, 1),
        )
        db.execSQL(
            "INSERT INTO sales (id, createdAtWall, customerName, status, discountMinor, totalMinor, note, voidedAtWall, idempotencyKey) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, T, null, "COMPLETED", 0, 2000, null, null, null),
        )
        db.close()

        helper.runMigrationsAndValidate(DB_NAME, 8, true, MIGRATION_7_8).use { migrated ->
            // The supplier tables are new and empty; the pre-v8 rows survived.
            assertEquals(0L, migrated.count("suppliers"))
            assertEquals(0L, migrated.count("supplier_purchases"))
            assertEquals(0L, migrated.count("supplier_purchase_items"))
            assertEquals(0L, migrated.count("supplier_payments"))
            assertEquals(1L, migrated.count("products"))
            assertEquals(1L, migrated.count("sales"))
            // The new indices exist.
            for (index in listOf(
                "index_suppliers_isArchived",
                "index_supplier_purchases_supplierId",
                "index_supplier_purchase_items_purchaseId",
                "index_supplier_payments_supplierId",
                "index_supplier_payments_purchaseId",
            )) {
                assertTrue(
                    migrated.stringValue(
                        "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = '$index'",
                    ) != null,
                )
            }
            // The foreign keys are declared as the entities say: RESTRICT everywhere
            // except purchase items, which cascade off their purchase.
            assertEquals(
                "suppliers|RESTRICT",
                migrated.foreignKey("supplier_purchases", "supplierId"),
            )
            assertEquals(
                "supplier_purchases|CASCADE",
                migrated.foreignKey("supplier_purchase_items", "purchaseId"),
            )
            assertEquals(
                "products|RESTRICT",
                migrated.foreignKey("supplier_purchase_items", "productId"),
            )
            assertEquals(
                "suppliers|RESTRICT",
                migrated.foreignKey("supplier_payments", "supplierId"),
            )
            assertEquals(
                "supplier_purchases|RESTRICT",
                migrated.foreignKey("supplier_payments", "purchaseId"),
            )
            // productId and purchaseId are nullable, as the entities declare.
            assertEquals(0, migrated.columnInfo("supplier_purchase_items", "productId").second)
            assertEquals(0, migrated.columnInfo("supplier_payments", "purchaseId").second)

            // Supplier records can be inserted, and the foreign keys are enforced:
            // a purchase for a supplier that does not exist is rejected.
            migrated.execSQL("PRAGMA foreign_keys=ON")
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL(
                    "INSERT INTO supplier_purchases (id, supplierId, totalAmount, paidAmount, purchaseDate, notes, createdAt) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>(1, 999, 10000, 0, T, null, T),
                )
            }
            migrated.execSQL(
                "INSERT INTO suppliers (id, name, phone, address, notes, isArchived, createdAt, updatedAt) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(1, "المورد الأول", "0100", "القاهرة", null, 0, T, T),
            )
            migrated.execSQL(
                "INSERT INTO supplier_purchases (id, supplierId, totalAmount, paidAmount, purchaseDate, notes, createdAt) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(1, 1, 10000, 6000, T, null, T),
            )
            // A linked item and a general payment (null purchaseId) both insert;
            // an item with no product keeps its name snapshot.
            migrated.execSQL(
                "INSERT INTO supplier_purchase_items (id, purchaseId, productId, productName, quantity, unitCost, lineTotal) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(1, 1, 1, "pepsi", 5, 2000, 10000),
            )
            migrated.execSQL(
                "INSERT INTO supplier_purchase_items (id, purchaseId, productId, productName, quantity, unitCost, lineTotal) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(2, 1, null, "منتج محذوف", 1, 500, 500),
            )
            migrated.execSQL(
                "INSERT INTO supplier_payments (id, supplierId, purchaseId, amount, paymentMethod, paymentDate, notes, createdAt) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(1, 1, 1, 2000, "CASH", T + 1, null, T + 1),
            )
            migrated.execSQL(
                "INSERT INTO supplier_payments (id, supplierId, purchaseId, amount, paymentMethod, paymentDate, notes, createdAt) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(2, 1, null, 1000, "CASH", T + 2, null, T + 2),
            )
            assertEquals(1L, migrated.count("suppliers"))
            assertEquals(1L, migrated.count("supplier_purchases"))
            assertEquals(2L, migrated.count("supplier_purchase_items"))
            assertEquals(2L, migrated.count("supplier_payments"))
            assertEquals("منتج محذوف", migrated.stringValue("SELECT productName FROM supplier_purchase_items WHERE id = 2"))
            assertNull(migrated.longValue("SELECT productId FROM supplier_purchase_items WHERE id = 2"))
            assertNull(migrated.longValue("SELECT purchaseId FROM supplier_payments WHERE id = 2"))
            // paidAmount is the running total paid against the purchase: 4000 paid at
            // creation plus the 2000 linked payment, so 10000 - 6000 is still owed.
            assertEquals(
                4000L,
                migrated.longValue(
                    "SELECT totalAmount - paidAmount FROM supplier_purchases WHERE id = 1",
                ),
            )
        }
    }

    // ---- v8 -> v9 -----------------------------------------------------------------

    @Test
    fun v8ToV9_staffTablesSeededAndShopUnchanged() {
        val db = helper.createDatabase(DB_NAME, 8)
        seedStation(db)
        db.execSQL(
            "INSERT INTO shop_settings (id, shopName, currencySymbol, roundingPolicy, minimumChargeMinor, defaultHourlyRateMinor, enabledPaymentMethods, logoUri, darkTheme, pinHash, pinSalt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "shop", "ج.م", "PER_MINUTE_NEAREST", 0, 3000, null, null, 1, "pin-hash", "pin-salt"),
        )
        db.execSQL(
            "INSERT INTO products (id, name, category, priceMinor, costMinor, stockQty, lowStockThreshold, trackStock, active) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "pepsi", "drinks", 1000, null, 7, 0, 1, 1),
        )
        db.execSQL(
            "INSERT INTO sales (id, createdAtWall, customerName, status, discountMinor, totalMinor, note, voidedAtWall, idempotencyKey, customerId) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, T, null, "COMPLETED", 0, 2000, null, null, null, null),
        )
        db.execSQL(
            "INSERT INTO expenses (id, category, amountMinor, note, spentAtWall, operatorId, voidedAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "RENT", 5000, null, T, null, null),
        )
        db.execSQL(
            "INSERT INTO audit_events (id, atWall, operatorId, action, entityType, entityId, detail) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, T, null, "SESSION_FINISHED", "session", 1, "total=2000"),
        )
        db.close()

        helper.runMigrationsAndValidate(DB_NAME, 9, true, MIGRATION_8_9).use { migrated ->
            assertEquals(9, migrated.version)
            // The shop is exactly as it was: PIN preserved, legacy mode, data intact.
            assertEquals("pin-hash", migrated.stringValue("SELECT pinHash FROM shop_settings WHERE id = 1"))
            assertEquals("pin-salt", migrated.stringValue("SELECT pinSalt FROM shop_settings WHERE id = 1"))
            assertEquals(
                "LEGACY_PIN",
                migrated.stringValue("SELECT authenticationMode FROM shop_settings WHERE id = 1"),
            )
            assertEquals(7L, migrated.longValue("SELECT stockQty FROM products WHERE id = 1"))
            assertEquals(2000L, migrated.longValue("SELECT totalMinor FROM sales WHERE id = 1"))
            assertEquals(5000L, migrated.longValue("SELECT amountMinor FROM expenses WHERE id = 1"))
            // Old audit entries keep their text and gain a null actor.
            assertEquals("SESSION_FINISHED", migrated.stringValue("SELECT action FROM audit_events WHERE id = 1"))
            assertEquals("total=2000", migrated.stringValue("SELECT detail FROM audit_events WHERE id = 1"))
            assertEquals(T, migrated.longValue("SELECT atWall FROM audit_events WHERE id = 1"))
            assertNull(migrated.longValue("SELECT actorStaffId FROM audit_events WHERE id = 1"))
            // Three seeded roles with fixed ids, no staff, no sessions, no overrides.
            assertEquals(3L, migrated.count("roles"))
            assertEquals(0L, migrated.count("staff"))
            assertEquals(0L, migrated.count("staff_sessions"))
            assertEquals(0L, migrated.count("staff_permission_overrides"))
            assertEquals("OWNER", migrated.stringValue("SELECT roleType FROM roles WHERE id = 1"))
            assertEquals("MANAGER", migrated.stringValue("SELECT roleType FROM roles WHERE id = 2"))
            assertEquals("CASHIER", migrated.stringValue("SELECT roleType FROM roles WHERE id = 3"))

            // All 39 permission cells (3 roles x 13), exact matrix: owner 13, manager 10, cashier 0.
            assertEquals(39L, migrated.count("role_permissions"))
            assertEquals(
                13L,
                migrated.longValue("SELECT COUNT(*) FROM role_permissions WHERE roleId = 1 AND isGranted = 1"),
            )
            assertEquals(
                10L,
                migrated.longValue("SELECT COUNT(*) FROM role_permissions WHERE roleId = 2 AND isGranted = 1"),
            )
            assertEquals(
                0L,
                migrated.longValue("SELECT COUNT(*) FROM role_permissions WHERE roleId = 3 AND isGranted = 1"),
            )
            for (denied in listOf("BACKUP_EXPORT", "BACKUP_IMPORT", "MANAGE_STAFF")) {
                assertEquals(
                    0L,
                    migrated.longValue(
                        "SELECT isGranted FROM role_permissions WHERE roleId = 2 AND permissionId = '$denied'",
                    ),
                )
            }
            for (granted in listOf(
                "APPLY_DISCOUNT", "VOID_SALE", "RECORD_EXPENSE",
                "VIEW_REPORTS", "DAY_CLOSING", "MANAGE_PRODUCTS",
                "MANAGE_STATIONS", "MANAGE_STATION_PRICING", "MANAGE_SUPPLIERS", "SUPPLIER_TRANSACTIONS",
            )) {
                assertEquals(
                    1L,
                    migrated.longValue(
                        "SELECT isGranted FROM role_permissions WHERE roleId = 2 AND permissionId = '$granted'",
                    ),
                )
            }

            // Indices exist, including the audit actor index.
            for (index in listOf(
                "index_roles_roleType",
                "index_staff_normalizedPhone",
                "index_staff_roleId",
                "index_staff_isActive",
                "index_staff_sessions_staffId",
                "index_staff_sessions_endedAt",
                "index_audit_events_actorStaffId",
            )) {
                assertTrue(
                    migrated.stringValue(
                        "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = '$index'",
                    ) != null,
                )
            }
            // Composite PK on role_permissions, FKs as declared.
            assertEquals(1, pkOf(migrated, "role_permissions", "roleId"))
            assertEquals(2, pkOf(migrated, "role_permissions", "permissionId"))
            assertEquals("roles|RESTRICT", migrated.foreignKey("staff", "roleId"))
            assertEquals("roles|CASCADE", migrated.foreignKey("role_permissions", "roleId"))
            assertEquals("staff|RESTRICT", migrated.foreignKey("staff_sessions", "staffId"))
            // Overrides: composite PK, FK to staff CASCADE.
            assertEquals(1, pkOf(migrated, "staff_permission_overrides", "staffId"))
            assertEquals(2, pkOf(migrated, "staff_permission_overrides", "permissionId"))
            assertEquals(
                "staff|CASCADE",
                migrated.foreignKey("staff_permission_overrides", "staffId"),
            )

            // Unique normalized phone and FK enforcement are real.
            migrated.execSQL("PRAGMA foreign_keys=ON")
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL(
                    "INSERT INTO staff (name, phone, normalizedPhone, roleId, credentialSalt, credentialHash, createdAt, updatedAt) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>("ghost", "01001234567", "01001234567", 999, ByteArray(0), ByteArray(0), T, T),
                )
            }
            migrated.execSQL(
                "INSERT INTO staff (id, name, phone, normalizedPhone, roleId, credentialSalt, credentialHash, createdAt, updatedAt) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(1, "owner", "01001234567", "01001234567", 1, ByteArray(0), ByteArray(0), T, T),
            )
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL(
                    "INSERT INTO staff (name, phone, normalizedPhone, roleId, credentialSalt, credentialHash, createdAt, updatedAt) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>("dupe", "01001234567", "01001234567", 3, ByteArray(0), ByteArray(0), T, T),
                )
            }
            // Defaults: credential version 1, active.
            assertEquals(1L, migrated.longValue("SELECT credentialVersion FROM staff WHERE id = 1"))
            assertEquals(1L, migrated.longValue("SELECT isActive FROM staff WHERE id = 1"))
            // An override for a missing staff member is refused by the FK…
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL(
                    "INSERT INTO staff_permission_overrides (staffId, permissionId, isGranted) " +
                        "VALUES (?, ?, ?)",
                    arrayOf<Any?>(999, "APPLY_DISCOUNT", 1),
                )
            }
            // …a real one lands, and deleting the staff row cascades it away.
            migrated.execSQL(
                "INSERT INTO staff_permission_overrides (staffId, permissionId, isGranted) " +
                    "VALUES (?, ?, ?)",
                arrayOf<Any?>(1, "APPLY_DISCOUNT", 1),
            )
            assertEquals(1L, migrated.count("staff_permission_overrides"))
            migrated.execSQL("DELETE FROM staff WHERE id = 1")
            assertEquals(0L, migrated.count("staff_permission_overrides"))
        }
    }

    // ---- v9 -> v10 ----------------------------------------------------------------

    @Test
    fun v9ToV10_syncTablesCreatedAndShopUnchanged() {
        val db = helper.createDatabase(DB_NAME, 9)
        seedStation(db)
        db.execSQL(
            "INSERT INTO products (id, name, category, priceMinor, costMinor, stockQty, lowStockThreshold, trackStock, active) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "pepsi", "drinks", 1000, null, 7, 0, 1, 1),
        )
        db.execSQL(
            "INSERT INTO sales (id, createdAtWall, customerName, status, discountMinor, totalMinor, note, voidedAtWall, idempotencyKey, customerId) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, T, null, "COMPLETED", 0, 2000, null, null, null, null),
        )
        // A real v9 device has the three seeded roles (MIGRATION_8_9 / onCreate);
        // createDatabase(9) from 9.json makes empty tables, so seed them here.
        for ((roleId, roleName, roleType) in listOf(
            Triple(1, "المالك", "OWNER"),
            Triple(2, "المدير", "MANAGER"),
            Triple(3, "الكاشير", "CASHIER"),
        )) {
            db.execSQL(
                "INSERT INTO roles (id, name, roleType, isSystemRole, createdAt, updatedAt) VALUES (?, ?, ?, 1, 0, 0)",
                arrayOf<Any?>(roleId, roleName, roleType),
            )
        }
        db.execSQL(
            "INSERT INTO staff (id, name, phone, normalizedPhone, roleId, credentialSalt, credentialHash, credentialVersion, isActive, createdAt, updatedAt, lastSignedInAt, deactivatedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "owner", "01001234567", "01001234567", 1, ByteArray(0), ByteArray(0), 0, 1, T, T, null, null),
        )
        db.close()

        helper.runMigrationsAndValidate(DB_NAME, 10, true, MIGRATION_9_10).use { migrated ->
            assertEquals(10, migrated.version)
            // Every existing record survives; sync starts unconfigured.
            assertEquals(7L, migrated.longValue("SELECT stockQty FROM products WHERE id = 1"))
            assertEquals(2000L, migrated.longValue("SELECT totalMinor FROM sales WHERE id = 1"))
            assertEquals(1L, migrated.count("staff"))
            assertEquals(3L, migrated.count("roles"))
            assertEquals(0L, migrated.count("sync_state"))
            assertEquals(0L, migrated.count("sync_peer"))

            // Columns as declared.
            assertEquals("TEXT", migrated.columnInfo("sync_state", "device_id").first)
            assertEquals(1, migrated.columnInfo("sync_state", "device_id").second)
            assertEquals(0, migrated.columnInfo("sync_state", "last_successful_sync_at").second)
            assertEquals("TEXT", migrated.columnInfo("sync_state", "last_snapshot_hash").first)
            assertEquals("BLOB", migrated.columnInfo("sync_peer", "encrypted_secret").first)
            assertEquals(1, pkOf(migrated, "sync_state", "id"))
            assertEquals(1, pkOf(migrated, "sync_peer", "peer_device_id"))

            // CHECK constraints are real: singleton id, role, booleans, generation.
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL(
                    "INSERT INTO sync_state (id, device_id, device_label, authority_role, sync_enabled, generation, created_at) " +
                        "VALUES (2, 'dev', 'label', 'PRIMARY', 0, 0, ?)",
                    arrayOf<Any?>(T),
                )
            }
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL(
                    "INSERT INTO sync_state (id, device_id, device_label, authority_role, sync_enabled, generation, created_at) " +
                        "VALUES (1, 'dev', 'label', 'BOSS', 0, 0, ?)",
                    arrayOf<Any?>(T),
                )
            }
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL(
                    "INSERT INTO sync_state (id, device_id, device_label, authority_role, sync_enabled, generation, created_at) " +
                        "VALUES (1, 'dev', 'label', 'MIRROR', 2, 0, ?)",
                    arrayOf<Any?>(T),
                )
            }
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL(
                    "INSERT INTO sync_state (id, device_id, device_label, authority_role, sync_enabled, generation, created_at) " +
                        "VALUES (1, 'dev', 'label', 'MIRROR', 0, -1, ?)",
                    arrayOf<Any?>(T),
                )
            }
            migrated.execSQL(
                "INSERT INTO sync_state (id, device_id, device_label, authority_role, sync_enabled, generation, created_at) " +
                    "VALUES (1, 'dev', 'label', 'PRIMARY', 1, 0, ?)",
                arrayOf<Any?>(T),
            )
            assertEquals(1L, migrated.count("sync_state"))
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL(
                    "INSERT INTO sync_peer (peer_device_id, peer_label, encrypted_secret, secret_nonce, public_key_fingerprint, paired_at, last_received_generation, enabled) " +
                        "VALUES ('peer', 'label', ?, ?, 'fp', ?, -1, 1)",
                    arrayOf<Any?>(ByteArray(1), ByteArray(1), T),
                )
            }
            migrated.execSQL(
                "INSERT INTO sync_peer (peer_device_id, peer_label, encrypted_secret, secret_nonce, public_key_fingerprint, paired_at, last_received_generation, enabled) " +
                    "VALUES ('peer', 'label', ?, ?, 'fp', ?, 0, 1)",
                arrayOf<Any?>(ByteArray(1), ByteArray(1), T),
            )
            assertEquals(1L, migrated.count("sync_peer"))
        }
    }

    /** 1-based position of [column] in [table]'s primary key, 0 when not part of it. */
    private fun pkOf(db: SupportSQLiteDatabase, table: String, column: String): Int {
        db.query("PRAGMA table_info($table)", emptyArray()).use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == column) return c.getInt(5)
            }
        }
        throw AssertionError("no column $column in $table")
    }

    // ---- M-7: no destructive fallback ----------------------------------------------

    @Test
    fun openingWithoutTheRequiredMigrationFailsInsteadOfWiping() {
        val db = helper.createDatabase(DB_NAME, 5)
        db.execSQL(
            "INSERT INTO sales (id, createdAtWall, customerName, status, discountMinor, totalMinor, note, voidedAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, T, null, "COMPLETED", 0, 2000, null, null),
        )
        db.close()

        // The current builder without the later migrations: the open must fail
        // loudly, never wipe.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val withoutMigration = Room.databaseBuilder(context, GameDeskDatabase::class.java, DB_NAME)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .allowMainThreadQueries()
            .build()
        assertThrows(IllegalStateException::class.java) {
            withoutMigration.openHelper.writableDatabase
        }
        withoutMigration.close()

        // The data is still there afterwards, and the full migration path opens it.
        val reopened = openMigrated()
        reopened.openHelper.writableDatabase.use { sqlite ->
            assertEquals(2000L, sqlite.longValue("SELECT totalMinor FROM sales WHERE id = 1"))
        }
        reopened.close()
    }

    // ---- schema drift ---------------------------------------------------------------

    @Test
    fun committedSchemasCoverEveryMigratableVersion() {
        // A future version bump without its schema fixture (and without its migration)
        // must fail the suite instead of shipping untested.
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val dir = GameDeskDatabase::class.java.canonicalName
        val files = assets.list(requireNotNull(dir))?.sortedBy { it.removeSuffix(".json").toIntOrNull() ?: Int.MAX_VALUE }.orEmpty()
        assertEquals(
            listOf(
                "1.json", "2.json", "3.json", "4.json", "5.json",
                "6.json", "7.json", "8.json", "9.json", "10.json",
            ),
            files,
        )

        val built = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            GameDeskDatabase::class.java,
        ).allowMainThreadQueries().build()
        val version = built.openHelper.writableDatabase.version
        built.close()
        assertEquals(11, version)

        val chain = listOf(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
            MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10,
            MIGRATION_10_11,
        )
        assertEquals(1, chain.first().startVersion)
        assertEquals(version, chain.last().endVersion)
        chain.zipWithNext { a, b -> assertEquals(a.endVersion, b.startVersion) }
    }

    // ---- fixtures -------------------------------------------------------------------

    private data class PaymentSeed(
        val amount: Long,
        val tip: Long,
        val paidAtWall: Long,
        val voidedAtWall: Long? = null,
    )

    private fun migrateV3ToV4(total: Long, payments: List<PaymentSeed>): SupportSQLiteDatabase {
        val db = helper.createDatabase(DB_NAME, 3)
        seedStation(db)
        seedSessionV2(db, id = 1, status = "COMPLETED", total = total)
        payments.forEachIndexed { index, seed ->
            seedPaymentV3(db, id = index + 1L, sessionId = 1, amount = seed.amount, tip = seed.tip,
                paidAtWall = seed.paidAtWall, voidedAtWall = seed.voidedAtWall)
        }
        db.close()
        return helper.runMigrationsAndValidate(DB_NAME, 4, true, MIGRATION_3_4)
    }

    private fun seedStation(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO stations (id, number, name, type, hourlyRateMinor, roundingPolicy, minimumChargeMinor, status, archived, activeSessionId, createdAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, 1, "PS5-1", "PS5", 3000, null, null, "AVAILABLE", 0, null, T),
        )
    }

    /** Session row as it exists in v1 (no plannedMillis / autoStop columns). */
    private fun seedSessionV1(db: SupportSQLiteDatabase, id: Long, status: String, total: Long?) {
        db.execSQL(
            "INSERT INTO sessions (id, stationId, customerName, status, hourlyRateMinor, roundingPolicy, minimumChargeMinor, startedAtWall, accumulatedMillis, runningSinceWall, runningSinceElapsed, runningSinceBootId, endedAtWall, playChargeMinor, discountMinor, totalMinor, note) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(id, 1, null, status, 3000, "PER_MINUTE_NEAREST", 0, T, 3_600_000, null, null, null,
                if (status == "COMPLETED") T + 3_600_000 else null, 500, 0, total, null),
        )
    }

    /** Session row as it exists in v2+ (plannedMillis / autoStop present, both unset). */
    private fun seedSessionV2(db: SupportSQLiteDatabase, id: Long, status: String, total: Long?) {
        db.execSQL(
            "INSERT INTO sessions (id, stationId, customerName, status, hourlyRateMinor, roundingPolicy, minimumChargeMinor, plannedMillis, autoStop, startedAtWall, accumulatedMillis, runningSinceWall, runningSinceElapsed, runningSinceBootId, endedAtWall, playChargeMinor, discountMinor, totalMinor, note) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(id, 1, null, status, 3000, "PER_MINUTE_NEAREST", 0, null, 0, T, 3_600_000, null, null, null,
                if (status == "COMPLETED") T + 3_600_000 else null, 500, 0, total, null),
        )
    }

    /** Payment row as it exists in v2 (no tipMinor column). */
    private fun seedPaymentV2(db: SupportSQLiteDatabase, id: Long, sessionId: Long, amount: Long, paidAtWall: Long) {
        db.execSQL(
            "INSERT INTO payments (id, sessionId, saleId, amountMinor, method, paidAtWall, reference, idempotencyKey, operatorId, voidedAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(id, sessionId, null, amount, "CASH", paidAtWall, null, "key-$id", null, null),
        )
    }

    /** Payment row as it exists in v3+ (tipMinor present). */
    private fun seedPaymentV3(
        db: SupportSQLiteDatabase,
        id: Long,
        sessionId: Long,
        amount: Long,
        tip: Long,
        paidAtWall: Long,
        voidedAtWall: Long? = null,
    ) {
        db.execSQL(
            "INSERT INTO payments (id, sessionId, saleId, amountMinor, tipMinor, method, paidAtWall, reference, idempotencyKey, operatorId, voidedAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(id, sessionId, null, amount, tip, "CASH", paidAtWall, null, "key-$id", null, voidedAtWall),
        )
    }

    /** Session-item row as it exists in v5 (no stockTakenQty column). */
    private fun seedSessionItemV5(
        db: SupportSQLiteDatabase,
        id: Long,
        sessionId: Long,
        productId: Long,
        quantity: Int,
        voidedAtWall: Long?,
    ) {
        db.execSQL(
            "INSERT INTO session_items (id, sessionId, productId, productName, unitPriceMinor, unitCostMinor, quantity, addedAtWall, voidedAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(id, sessionId, productId, "pepsi", 1000, null, quantity, T, voidedAtWall),
        )
    }

    /** Sale-item row as it exists in v5 (no stockTakenQty column). */
    private fun seedSaleItemV5(db: SupportSQLiteDatabase, id: Long, saleId: Long, productId: Long, quantity: Int) {
        db.execSQL(
            "INSERT INTO sale_items (id, saleId, productId, productName, unitPriceMinor, unitCostMinor, quantity) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(id, saleId, productId, "pepsi", 1000, null, quantity),
        )
    }

    /** One row in every v1 table, for the chained 1 -> 6 test. */
    private fun seedV1Everywhere(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO shop_settings (id, shopName, currencySymbol, roundingPolicy, minimumChargeMinor, logoUri, darkTheme, pinHash, pinSalt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "shop", "", "PER_MINUTE_NEAREST", 0, null, 1, null, null),
        )
        seedStation(db)
        seedSessionV1(db, id = 1, status = "COMPLETED", total = 500)
        db.execSQL(
            "INSERT INTO session_pauses (id, sessionId, pausedAtWall, resumedAtWall) VALUES (?, ?, ?, ?)",
            arrayOf<Any?>(1, 1, T + 1, T + 2),
        )
        db.execSQL(
            "INSERT INTO products (id, name, category, priceMinor, costMinor, stockQty, lowStockThreshold, trackStock, active) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "pepsi", "drinks", 1000, null, 10, 0, 1, 1),
        )
        seedSessionItemV5(db, id = 1, sessionId = 1, productId = 1, quantity = 2, voidedAtWall = null)
        db.execSQL(
            "INSERT INTO sales (id, createdAtWall, customerName, status, discountMinor, totalMinor, note, voidedAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, T, null, "COMPLETED", 0, 2000, null, null),
        )
        seedSaleItemV5(db, id = 1, saleId = 1, productId = 1, quantity = 2)
        seedPaymentV2(db, id = 1, sessionId = 1, amount = 700, paidAtWall = T + 1)
        db.execSQL(
            "INSERT INTO expenses (id, category, amountMinor, note, spentAtWall, operatorId, voidedAtWall) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "RENT", 5000, null, T, null, null),
        )
        db.execSQL(
            "INSERT INTO daily_closings (id, businessDate, closedAtWall, playRevenueMinor, itemsRevenueMinor, totalSalesMinor, collectedMinor, collectedCashMinor, expensesMinor, outstandingMinor, sessionsCount, expectedCashMinor, actualCashMinor, differenceMinor, note, operatorId) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "2026-12-10", T, 500, 2000, 2500, 2500, 2500, 0, 0, 1, 2500, 2500, 0, null, null),
        )
        db.execSQL(
            "INSERT INTO operators (id, name, role, pinHash, pinSalt, active) VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "owner", "OWNER", null, null, 1),
        )
        db.execSQL(
            "INSERT INTO audit_events (id, atWall, operatorId, action, entityType, entityId, detail) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, T, null, "SESSION_STARTED", "session", 1, null),
        )
    }

    // ---- v10 -> v11 -----------------------------------------------------------------

    @Test
    fun v10ToV11_openingCashKeepsExistingClosingsExactly() {
        val db = helper.createDatabase(DB_NAME, 10)
        db.execSQL(
            "INSERT INTO daily_closings (id, businessDate, closedAtWall, playRevenueMinor, itemsRevenueMinor, " +
                "totalSalesMinor, collectedMinor, collectedCashMinor, expensesMinor, outstandingMinor, sessionsCount, " +
                "expectedCashMinor, actualCashMinor, differenceMinor, note, operatorId) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(1, "2026-12-01", T, 5000, 0, 5000, 5000, 5000, 1000, 0, 3, 4000, 4000, 0, null, null),
        )
        db.close()

        // Room itself runs 10 -> 11 here and validates the result against the compiled schema,
        // so this test does not depend on a generated 11.json being committed to the repo.
        val migrated = openMigrated()
        try {
            val raw = migrated.openHelper.writableDatabase
            assertEquals(11, raw.version)
            // The closing written before floats existed keeps every stored figure; it gains a 0 float.
            assertEquals(4000L, raw.longValue("SELECT expectedCashMinor FROM daily_closings WHERE id = 1"))
            assertEquals(4000L, raw.longValue("SELECT actualCashMinor FROM daily_closings WHERE id = 1"))
            assertEquals(0L, raw.longValue("SELECT differenceMinor FROM daily_closings WHERE id = 1"))
            assertEquals(0L, raw.longValue("SELECT openingCashMinor FROM daily_closings WHERE id = 1"))
            assertEquals(0L, raw.count("day_openings"))
        } finally {
            migrated.close()
        }
    }

    private fun openMigrated(): GameDeskDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.databaseBuilder(context, GameDeskDatabase::class.java, DB_NAME)
            .addMigrations(
                MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
                MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10,
                MIGRATION_10_11,
            MIGRATION_10_11,
            )
            .allowMainThreadQueries()
            .build()
    }

    // ---- raw-query helpers ----------------------------------------------------------

    private fun SupportSQLiteDatabase.count(table: String): Long =
        query("SELECT COUNT(*) FROM $table", emptyArray()).use { c ->
            assertTrue(c.moveToFirst())
            c.getLong(0)
        }

    private fun SupportSQLiteDatabase.longValue(sql: String, vararg args: Any?): Long? =
        query(sql, args).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    private fun SupportSQLiteDatabase.stringValue(sql: String, vararg args: Any?): String? =
        query(sql, args).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }

    /** (type, notNull, defaultValue) of one column, from PRAGMA table_info. */
    private fun SupportSQLiteDatabase.columnInfo(table: String, column: String): Triple<String, Int, String?> {
        query("PRAGMA table_info($table)", emptyArray()).use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == column) return Triple(c.getString(2), c.getInt(3), c.getString(4))
            }
        }
        throw AssertionError("no column $column in $table")
    }

    /** "parentTable|onDelete" of the foreign key on one column, from PRAGMA foreign_key_list. */
    private fun SupportSQLiteDatabase.foreignKey(table: String, column: String): String {
        query("PRAGMA foreign_key_list($table)", emptyArray()).use { c ->
            while (c.moveToNext()) {
                if (c.getString(3) == column) return "${c.getString(2)}|${c.getString(6)}"
            }
        }
        throw AssertionError("no foreign key on $table.$column")
    }

    private companion object {
        const val DB_NAME = "migration-test.db"
        const val T = 1_800_000_000_000L
    }
}

