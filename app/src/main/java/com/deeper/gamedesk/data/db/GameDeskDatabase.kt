package com.deeper.gamedesk.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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
        Operator::class,
        AuditEvent::class,
    ],
    version = 8,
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
    abstract fun backupDao(): BackupDao

    companion object {
        const val FILE_NAME = "gamedesk.db"

        // No destructive fallback: a schema change must ship with a real migration.
        fun create(context: Context): GameDeskDatabase =
            Room.databaseBuilder(context.applicationContext, GameDeskDatabase::class.java, FILE_NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                .build()
    }
}
