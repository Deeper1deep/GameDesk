package com.deeper.gamedesk.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Bulk access for backup/restore only. Reads every row of every table and writes them back on
 * restore. The restore runs inside one transaction: either the whole backup lands or nothing
 * changes, and validation happens before any row is touched.
 */
@Dao
interface BackupDao {

    @Query("SELECT * FROM customers")
    suspend fun allCustomers(): List<Customer>

    @Query("SELECT * FROM shop_settings")
    suspend fun allSettings(): List<ShopSettings>

    @Query("SELECT * FROM stations")
    suspend fun allStations(): List<Station>

    @Query("SELECT * FROM sessions")
    suspend fun allSessions(): List<Session>

    @Query("SELECT * FROM session_pauses")
    suspend fun allSessionPauses(): List<SessionPause>

    @Query("SELECT * FROM session_items")
    suspend fun allSessionItems(): List<SessionItem>

    @Query("SELECT * FROM products")
    suspend fun allProducts(): List<Product>

    @Query("SELECT * FROM sales")
    suspend fun allSales(): List<Sale>

    @Query("SELECT * FROM sale_items")
    suspend fun allSaleItems(): List<SaleItem>

    @Query("SELECT * FROM payments")
    suspend fun allPayments(): List<Payment>

    @Query("SELECT * FROM expenses")
    suspend fun allExpenses(): List<Expense>

    @Query("SELECT * FROM daily_closings")
    suspend fun allDailyClosings(): List<DailyClosing>

    @Query("SELECT * FROM operators")
    suspend fun allOperators(): List<Operator>

    @Query("SELECT * FROM audit_events")
    suspend fun allAuditEvents(): List<AuditEvent>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCustomers(rows: List<Customer>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSettings(rows: List<ShopSettings>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertStations(rows: List<Station>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSessions(rows: List<Session>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSessionPauses(rows: List<SessionPause>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSessionItems(rows: List<SessionItem>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertProducts(rows: List<Product>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSales(rows: List<Sale>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSaleItems(rows: List<SaleItem>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPayments(rows: List<Payment>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertExpenses(rows: List<Expense>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertDailyClosings(rows: List<DailyClosing>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertOperators(rows: List<Operator>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAuditEvents(rows: List<AuditEvent>)

    // Delete children before parents so foreign keys never block the wipe.
    @Query("DELETE FROM payments")
    suspend fun deletePayments()

    @Query("DELETE FROM session_items")
    suspend fun deleteSessionItems()

    @Query("DELETE FROM session_pauses")
    suspend fun deleteSessionPauses()

    @Query("DELETE FROM sale_items")
    suspend fun deleteSaleItems()

    @Query("DELETE FROM sales")
    suspend fun deleteSales()

    @Query("DELETE FROM sessions")
    suspend fun deleteSessions()

    @Query("DELETE FROM customers")
    suspend fun deleteCustomers()

    @Query("DELETE FROM expenses")
    suspend fun deleteExpenses()

    @Query("DELETE FROM daily_closings")
    suspend fun deleteDailyClosings()

    @Query("DELETE FROM audit_events")
    suspend fun deleteAuditEvents()

    @Query("DELETE FROM stations")
    suspend fun deleteStations()

    @Query("DELETE FROM products")
    suspend fun deleteProducts()

    @Query("DELETE FROM operators")
    suspend fun deleteOperators()

    @Query("DELETE FROM shop_settings")
    suspend fun deleteSettings()
}
