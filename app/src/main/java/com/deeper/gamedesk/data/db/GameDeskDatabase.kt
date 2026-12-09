package com.deeper.gamedesk.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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
    version = 5,
    exportSchema = true,
)
abstract class GameDeskDatabase : RoomDatabase() {
    abstract fun settingsDao(): SettingsDao
    abstract fun stationDao(): StationDao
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
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .build()
    }
}
