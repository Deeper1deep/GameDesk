package com.deeper.gamedesk.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.deeper.gamedesk.data.auth.StaffSeed

/**
 * v7: customers and loyalty.
 *
 * - New `customers` table: id, name, phone, note, points (never negative), active,
 *   createdAtWall.
 * - `sessions.customerId` / `sales.customerId` (nullable): the customer the session
 *   or sale belongs to. Pre-v7 rows keep NULL (a walk-in with no customer record).
 * - No foreign key on either column: SQLite cannot add one to an existing table
 *   with ALTER TABLE, and rebuilding sessions/sales would break the payments,
 *   session items and pauses that reference them. See [Session.customerId].
 * - Indices on both customerId columns, so looking up a customer's sessions and
 *   sales does not scan the tables.
 */
val MIGRATION_6_7: Migration = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `customers` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `phone` TEXT, `note` TEXT, `points` INTEGER NOT NULL, `active` INTEGER NOT NULL, `createdAtWall` INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_active` ON `customers` (`active`)")
        db.execSQL("ALTER TABLE sessions ADD COLUMN customerId INTEGER")
        db.execSQL("ALTER TABLE sales ADD COLUMN customerId INTEGER")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_sessions_customerId` ON `sessions` (`customerId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_customerId` ON `sales` (`customerId`)")
    }
}

/**
 * v8: supplier management and purchase tracking.
 *
 * - New `suppliers` table: id, name, phone, address, notes, isArchived, createdAt, updatedAt.
 * - New `supplier_purchases` table: id, supplierId (FK RESTRICT), totalAmount, paidAmount,
 *   purchaseDate, notes, createdAt.
 * - New `supplier_purchase_items` table: id, purchaseId (FK CASCADE), productId (nullable,
 *   FK RESTRICT), productName snapshot, quantity, unitCost, lineTotal.
 * - New `supplier_payments` table: id, supplierId (FK RESTRICT), purchaseId (nullable,
 *   FK RESTRICT), amount, paymentMethod (a PaymentMethod enum name), paymentDate, notes,
 *   createdAt.
 * - Real foreign keys are safe here: these are NEW tables created by the migration, not
 *   ALTERs on existing tables, so no rebuild is needed.
 */
val MIGRATION_7_8: Migration = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `suppliers` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `phone` TEXT, `address` TEXT, `notes` TEXT, `isArchived` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_suppliers_isArchived` ON `suppliers` (`isArchived`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `supplier_purchases` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `supplierId` INTEGER NOT NULL, `totalAmount` INTEGER NOT NULL, `paidAmount` INTEGER NOT NULL, `purchaseDate` INTEGER NOT NULL, `notes` TEXT, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`supplierId`) REFERENCES `suppliers`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_supplier_purchases_supplierId` ON `supplier_purchases` (`supplierId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `supplier_purchase_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `purchaseId` INTEGER NOT NULL, `productId` INTEGER, `productName` TEXT NOT NULL, `quantity` INTEGER NOT NULL, `unitCost` INTEGER NOT NULL, `lineTotal` INTEGER NOT NULL, FOREIGN KEY(`purchaseId`) REFERENCES `supplier_purchases`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`productId`) REFERENCES `products`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_supplier_purchase_items_purchaseId` ON `supplier_purchase_items` (`purchaseId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `supplier_payments` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `supplierId` INTEGER NOT NULL, `purchaseId` INTEGER, `amount` INTEGER NOT NULL, `paymentMethod` TEXT NOT NULL, `paymentDate` INTEGER NOT NULL, `notes` TEXT, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`supplierId`) REFERENCES `suppliers`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT , FOREIGN KEY(`purchaseId`) REFERENCES `supplier_purchases`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_supplier_payments_supplierId` ON `supplier_payments` (`supplierId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_supplier_payments_purchaseId` ON `supplier_payments` (`purchaseId`)")
    }
}

/**
 * v9: employee accounts and role-based permissions.
 *
 * - New `roles` table: the three built-in roles with fixed ids 1/2/3 (owner,
 *   manager, cashier), seeded below. `roleType` is unique.
 * - New `staff` table: one row per employee; `normalizedPhone` is unique across
 *   all staff, `roleId` references roles (RESTRICT). Only a salted PBKDF2
 *   verifier is stored, never the passcode.
 * - New `role_permissions` table: the explicit 3x9 grant matrix, seeded below;
 *   composite primary key, FK to roles (CASCADE).
 * - New `staff_permission_overrides` table: per-employee grants/denials that
 *   win over the role default; clearing a row falls back to the role.
 * - New `staff_sessions` table: sign-in history; at most one active row.
 * - `audit_events.actorStaffId` (nullable, indexed, deliberately no foreign
 *   key): who performed each action in staff mode. Pre-v9 rows keep NULL —
 *   history is never rewritten or attributed after the fact.
 * - `shop_settings.authenticationMode` defaults to 'LEGACY_PIN': an upgrading
 *   shop keeps the shared PIN exactly as before, PIN hash included, until the
 *   owner explicitly activates staff accounts.
 * - Real foreign keys are safe here: these are NEW tables, not ALTERs.
 */
val MIGRATION_8_9: Migration = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `roles` (`id` INTEGER NOT NULL, `name` TEXT NOT NULL, `roleType` TEXT NOT NULL, `isSystemRole` INTEGER NOT NULL DEFAULT 1, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_roles_roleType` ON `roles` (`roleType`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `staff` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `phone` TEXT NOT NULL, `normalizedPhone` TEXT NOT NULL, `roleId` INTEGER NOT NULL, `credentialSalt` BLOB NOT NULL, `credentialHash` BLOB NOT NULL, `credentialVersion` INTEGER NOT NULL DEFAULT 1, `isActive` INTEGER NOT NULL DEFAULT 1, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `lastSignedInAt` INTEGER, `deactivatedAt` INTEGER, FOREIGN KEY(`roleId`) REFERENCES `roles`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_staff_normalizedPhone` ON `staff` (`normalizedPhone`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_staff_roleId` ON `staff` (`roleId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_staff_isActive` ON `staff` (`isActive`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `role_permissions` (`roleId` INTEGER NOT NULL, `permissionId` TEXT NOT NULL, `isGranted` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`roleId`, `permissionId`), FOREIGN KEY(`roleId`) REFERENCES `roles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `staff_permission_overrides` (`staffId` INTEGER NOT NULL, `permissionId` TEXT NOT NULL, `isGranted` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`staffId`, `permissionId`), FOREIGN KEY(`staffId`) REFERENCES `staff`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `staff_sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `staffId` INTEGER NOT NULL, `startedAt` INTEGER NOT NULL, `lastActivityAt` INTEGER NOT NULL, `endedAt` INTEGER, `endReason` TEXT, FOREIGN KEY(`staffId`) REFERENCES `staff`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_staff_sessions_staffId` ON `staff_sessions` (`staffId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_staff_sessions_endedAt` ON `staff_sessions` (`endedAt`)")
        db.execSQL("ALTER TABLE audit_events ADD COLUMN actorStaffId INTEGER")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_events_actorStaffId` ON `audit_events` (`actorStaffId`)")
        db.execSQL("ALTER TABLE shop_settings ADD COLUMN authenticationMode TEXT NOT NULL DEFAULT 'LEGACY_PIN'")
        StaffSeed.statements().forEach(db::execSQL)
    }
}

/** v2: sessions can have a planned duration (countdown) and an automatic stop. */
val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE sessions ADD COLUMN plannedMillis INTEGER")
        db.execSQL("ALTER TABLE sessions ADD COLUMN autoStop INTEGER NOT NULL DEFAULT 0")
    }
}

/** v5: shop defaults grow: a default hourly rate for new stations and enabled payment methods. */
val MIGRATION_4_5: Migration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE shop_settings ADD COLUMN defaultHourlyRateMinor INTEGER")
        db.execSQL("ALTER TABLE shop_settings ADD COLUMN enabledPaymentMethods TEXT")
    }
}

/** v3: payments can carry a tip (change the customer chose to leave). */
val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE payments ADD COLUMN tipMinor INTEGER NOT NULL DEFAULT 0")
    }
}

/**
 * v6: stock taken at sale time is recorded on the line, and stand-alone sales get their own
 * idempotency key.
 *
 * - `session_items.stockTakenQty` / `sale_items.stockTakenQty`: units of stock the line
 *   actually took (quantity when the product tracked stock at sale time, else 0). Void
 *   paths restock exactly this number, so a later change to the product's trackStock flag
 *   cannot rewrite what a past sale meant.
 * - `sales.idempotencyKey` (nullable) + unique index: replaying a sale with the same key
 *   returns the existing sale instead of creating a second one.
 *
 * - `payments` is rebuilt without a default on `tipMinor`: MIGRATION_2_3 had to add
 *   that column with `DEFAULT 0` (the only way to ADD a NOT NULL column), but the v6
 *   entities declare no default, so a database that travelled 2->3->4->5->6 ended with
 *   a different table definition than a fresh v6 database. The rebuild copies every
 *   row and recreates all four indices, so the migrated schema agrees with the
 *   exported v6 schema exactly. Nothing references payments, so the DROP is safe.
 *   This runs here, in the last migration, so every device reaching v6 gets the
 *   reconciled table — fixing it in MIGRATION_2_3 instead would not help devices
 *   already past v3. v6 has not shipped yet, so no device has run this migration.
 *
 * Backfill of `stockTakenQty` is BEST-EFFORT ONLY: it reads the product's CURRENT
 * `trackStock` flag, which may have changed since the sale. A line whose product tracked
 * stock then but does not now is backfilled 0 (its stock can no longer be proven to be
 * held out), and a line whose product does not track stock now but did then is backfilled
 * with its quantity. Only live lines are backfilled — voided lines are inert (their stock
 * was already returned, or the void already stands) — so they keep 0. Pre-v6 rows therefore
 * carry an approximation, not a fact; rows created after v6 record the flag at sale time.
 * `sales.idempotencyKey` is NOT backfilled: pre-v6 sales never recorded a key, and
 * inventing one would be a lie. They stay NULL (the unique index allows many NULLs).
 */
val MIGRATION_5_6: Migration = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE session_items ADD COLUMN stockTakenQty INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE sale_items ADD COLUMN stockTakenQty INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE sales ADD COLUMN idempotencyKey TEXT")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_sales_idempotencyKey ON sales(idempotencyKey)")
        db.execSQL(
            "UPDATE session_items SET stockTakenQty = quantity WHERE voidedAtWall IS NULL " +
                "AND productId IN (SELECT id FROM products WHERE trackStock = 1)",
        )
        db.execSQL(
            "UPDATE sale_items SET stockTakenQty = quantity " +
                "WHERE saleId IN (SELECT id FROM sales WHERE status = 'COMPLETED') " +
                "AND productId IN (SELECT id FROM products WHERE trackStock = 1)",
        )
        // Rebuild payments without the tipMinor default (see the KDoc above).
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `payments_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sessionId` INTEGER, `saleId` INTEGER, `amountMinor` INTEGER NOT NULL, `tipMinor` INTEGER NOT NULL, `method` TEXT NOT NULL, `paidAtWall` INTEGER NOT NULL, `reference` TEXT, `idempotencyKey` TEXT NOT NULL, `operatorId` INTEGER, `voidedAtWall` INTEGER, FOREIGN KEY(`sessionId`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT , FOREIGN KEY(`saleId`) REFERENCES `sales`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
        )
        db.execSQL(
            "INSERT INTO `payments_new` (`id`, `sessionId`, `saleId`, `amountMinor`, `tipMinor`, `method`, `paidAtWall`, `reference`, `idempotencyKey`, `operatorId`, `voidedAtWall`) SELECT `id`, `sessionId`, `saleId`, `amountMinor`, `tipMinor`, `method`, `paidAtWall`, `reference`, `idempotencyKey`, `operatorId`, `voidedAtWall` FROM `payments`",
        )
        db.execSQL("DROP TABLE `payments`")
        db.execSQL("ALTER TABLE `payments_new` RENAME TO `payments`")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_payments_sessionId` ON `payments` (`sessionId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_payments_saleId` ON `payments` (`saleId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_payments_paidAtWall` ON `payments` (`paidAtWall`)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_payments_idempotencyKey` ON `payments` (`idempotencyKey`)")
    }
}

/**
 * v4: overpayments whose change was RETURNED were recorded with the full handed amount, which
 * inflated the collected figures and pushed session debts negative. Repair: for every session,
 * replay its payments in order and cap the bill-applied part at what was still owed; the
 * returned change is dropped from amountMinor. Tips (already split into tipMinor) are kept.
 */
val MIGRATION_3_4: Migration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.query("SELECT id, totalMinor FROM sessions WHERE totalMinor IS NOT NULL").use { sessions ->
            while (sessions.moveToNext()) {
                val sessionId = sessions.getLong(0)
                val total = sessions.getLong(1)
                var applied = 0L
                val fixes = mutableListOf<Pair<Long, Long>>()
                db.query(
                    "SELECT id, amountMinor, tipMinor FROM payments " +
                        "WHERE sessionId = $sessionId AND voidedAtWall IS NULL ORDER BY paidAtWall, id",
                ).use { pays ->
                    while (pays.moveToNext()) {
                        val amount = pays.getLong(1)
                        val tip = pays.getLong(2)
                        val kept = minOf(amount - tip, maxOf(total - applied, 0L)) + tip
                        applied += kept - tip
                        if (kept != amount) fixes.add(pays.getLong(0) to kept)
                    }
                }
                fixes.forEach { (id, kept) ->
                    db.execSQL("UPDATE payments SET amountMinor = $kept WHERE id = $id")
                }
            }
        }
    }
}

/**
 * v10: optional device-to-device synchronization (mirror design).
 *
 * - New `sync_state` singleton: this device's identity and role, created by
 *   the app initialization path when the owner configures sync — the
 *   migration inserts nothing, so an upgrading shop is unconfigured and
 *   behaves exactly as before. `last_snapshot_hash` (the one adaptation
 *   beyond the spec's logical schema) records the divergence hash of the
 *   last snapshot a mirror applied.
 * - New `sync_peer`: paired devices; the shared secret is stored only
 *   AES-GCM-encrypted under an Android Keystore key, never raw.
 * - CHECK constraints live in this SQL; Room entities cannot declare them,
 *   and Room's schema comparison does not include them.
 * - No existing table is touched.
 */
val MIGRATION_9_10: Migration = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_state` (`id` INTEGER NOT NULL, `device_id` TEXT NOT NULL, `device_label` TEXT NOT NULL, `authority_role` TEXT NOT NULL, `sync_enabled` INTEGER NOT NULL, `generation` INTEGER NOT NULL, `last_successful_sync_at` INTEGER, `last_snapshot_hash` TEXT, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`), CHECK (`id` = 1), CHECK (`authority_role` IN ('PRIMARY', 'MIRROR')), CHECK (`sync_enabled` IN (0, 1)), CHECK (`generation` >= 0))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_peer` (`peer_device_id` TEXT NOT NULL, `peer_label` TEXT NOT NULL, `encrypted_secret` BLOB NOT NULL, `secret_nonce` BLOB NOT NULL, `public_key_fingerprint` TEXT NOT NULL, `paired_at` INTEGER NOT NULL, `last_successful_sync_at` INTEGER, `last_received_generation` INTEGER NOT NULL, `enabled` INTEGER NOT NULL, PRIMARY KEY(`peer_device_id`), CHECK (`last_received_generation` >= 0), CHECK (`enabled` IN (0, 1)))",
        )
    }
}

/**
 * v11: the cash the drawer starts the day with.
 *
 * - New `day_openings` table: one row per business date, the float entered when the day is
 *   opened. A day with no row is a day whose float was never recorded.
 * - `daily_closings.openingCashMinor` (NOT NULL DEFAULT 0): the float a closing used, kept on
 *   the record so an old closing still explains its own expected cash. Pre-v11 closings keep
 *   0 and therefore read exactly as they did before floats existed.
 * - No existing value is rewritten by this migration.
 */
val MIGRATION_10_11: Migration = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `day_openings` (`businessDate` TEXT NOT NULL, `openingCashMinor` INTEGER NOT NULL, `recordedAtWall` INTEGER NOT NULL, PRIMARY KEY(`businessDate`))",
        )
        db.execSQL("ALTER TABLE daily_closings ADD COLUMN openingCashMinor INTEGER NOT NULL DEFAULT 0")
    }
}

@Database(
    entities = [
        ShopSettings::class,
        Station::class,
        Customer::class,
        Supplier::class,
        SupplierPurchase::class,
        SupplierPurchaseItem::class,
        SupplierPayment::class,
        Session::class,
        SessionPause::class,
        Product::class,
        SessionItem::class,
        Sale::class,
        SaleItem::class,
        Payment::class,
        Expense::class,
        DailyClosing::class,
        DayOpening::class,
        Operator::class,
        AuditEvent::class,
        StaffRole::class,
        Staff::class,
        RolePermission::class,
        StaffPermissionOverride::class,
        StaffSession::class,
        SyncState::class,
        SyncPeer::class,
    ],
    version = 11,
    exportSchema = true,
)
abstract class GameDeskDatabase : RoomDatabase() {
    abstract fun settingsDao(): SettingsDao
    abstract fun stationDao(): StationDao
    abstract fun customerDao(): CustomerDao
    abstract fun supplierDao(): SupplierDao
    abstract fun supplierPurchaseDao(): SupplierPurchaseDao
    abstract fun supplierPaymentDao(): SupplierPaymentDao
    abstract fun sessionDao(): SessionDao
    abstract fun sessionItemDao(): SessionItemDao
    abstract fun paymentDao(): PaymentDao
    abstract fun auditDao(): AuditDao
    abstract fun productDao(): ProductDao
    abstract fun saleDao(): SaleDao
    abstract fun expenseDao(): ExpenseDao
    abstract fun reportDao(): ReportDao
    abstract fun closingDao(): ClosingDao
    abstract fun dayOpeningDao(): DayOpeningDao
    abstract fun backupDao(): BackupDao
    abstract fun staffRoleDao(): StaffRoleDao
    abstract fun staffDao(): StaffDao
    abstract fun rolePermissionDao(): RolePermissionDao
    abstract fun staffPermissionOverrideDao(): StaffPermissionOverrideDao
    abstract fun staffSessionDao(): StaffSessionDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun syncPeerDao(): SyncPeerDao

    companion object {
        const val FILE_NAME = "gamedesk.db"

        /**
         * Seeds the built-in roles and permission matrix on a FRESH install,
         * which never runs MIGRATION_8_9. INSERT OR IGNORE, so it can never
         * overwrite an edited matrix. Exposed so tests that build the database
         * directly seed exactly the way production does.
         */
        val SEED_CALLBACK: RoomDatabase.Callback = object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                StaffSeed.statements().forEach(db::execSQL)
            }
        }

        // No destructive fallback: a schema change must ship with a real migration.
        fun create(context: Context): GameDeskDatabase =
            Room.databaseBuilder(context.applicationContext, GameDeskDatabase::class.java, FILE_NAME)
                .addMigrations(
                    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
                    MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10,
                    MIGRATION_10_11,
                )
                .addCallback(SEED_CALLBACK)
                .build()
    }
}

