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

/** v3: payments can carry a tip (change the customer chose to leave). */
val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE payments ADD COLUMN tipMinor INTEGER NOT NULL DEFAULT 0")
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
    version = 3,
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

    companion object {
        const val FILE_NAME = "gamedesk.db"

        // No destructive fallback: a schema change must ship with a real migration.
        fun create(context: Context): GameDeskDatabase =
            Room.databaseBuilder(context.applicationContext, GameDeskDatabase::class.java, FILE_NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
    }
}
