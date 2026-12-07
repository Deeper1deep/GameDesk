package com.deeper.gamedesk.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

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
    version = 1,
    exportSchema = true,
)
abstract class GameDeskDatabase : RoomDatabase() {
    abstract fun settingsDao(): SettingsDao
    abstract fun stationDao(): StationDao
    abstract fun sessionDao(): SessionDao
    abstract fun sessionItemDao(): SessionItemDao
    abstract fun paymentDao(): PaymentDao

    abstract fun auditDao(): AuditDao

    companion object {
        const val FILE_NAME = "gamedesk.db"

        // No destructive fallback: a schema change must ship with a real, tested migration.
        fun create(context: Context): GameDeskDatabase =
            Room.databaseBuilder(context.applicationContext, GameDeskDatabase::class.java, FILE_NAME).build()
    }
}
