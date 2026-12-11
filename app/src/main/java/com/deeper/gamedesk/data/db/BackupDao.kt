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

    @Query("SELECT * FROM suppliers")
    suspend fun allSuppliers(): List<Supplier>

    @Query("SELECT * FROM supplier_purchases")
    suspend fun allSupplierPurchases(): List<SupplierPurchase>

    @Query("SELECT * FROM supplier_purchase_items")
    suspend fun allSupplierPurchaseItems(): List<SupplierPurchaseItem>

    @Query("SELECT * FROM supplier_payments")
    suspend fun allSupplierPayments(): List<SupplierPayment>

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

    @Query("SELECT * FROM day_openings")
    suspend fun allDayOpenings(): List<DayOpening>

    @Query("SELECT * FROM operators")
    suspend fun allOperators(): List<Operator>

    @Query("SELECT * FROM audit_events")
    suspend fun allAuditEvents(): List<AuditEvent>

    @Query("SELECT * FROM staff")
    suspend fun allStaff(): List<Staff>

    @Query("SELECT * FROM roles")
    suspend fun allRoles(): List<StaffRole>

    @Query("SELECT * FROM role_permissions")
    suspend fun allRolePermissions(): List<RolePermission>

    @Query("SELECT * FROM staff_permission_overrides")
    suspend fun allStaffPermissionOverrides(): List<StaffPermissionOverride>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCustomers(rows: List<Customer>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSuppliers(rows: List<Supplier>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSupplierPurchases(rows: List<SupplierPurchase>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSupplierPurchaseItems(rows: List<SupplierPurchaseItem>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSupplierPayments(rows: List<SupplierPayment>)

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
    suspend fun insertDayOpenings(rows: List<DayOpening>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertOperators(rows: List<Operator>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAuditEvents(rows: List<AuditEvent>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertStaff(rows: List<Staff>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRoles(rows: List<StaffRole>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRolePermissions(rows: List<RolePermission>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertStaffPermissionOverrides(rows: List<StaffPermissionOverride>)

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

    @Query("DELETE FROM supplier_payments")
    suspend fun deleteSupplierPayments()

    @Query("DELETE FROM supplier_purchase_items")
    suspend fun deleteSupplierPurchaseItems()

    @Query("DELETE FROM supplier_purchases")
    suspend fun deleteSupplierPurchases()

    @Query("DELETE FROM suppliers")
    suspend fun deleteSuppliers()

    @Query("DELETE FROM expenses")
    suspend fun deleteExpenses()

    @Query("DELETE FROM daily_closings")
    suspend fun deleteDailyClosings()

    @Query("DELETE FROM day_openings")
    suspend fun deleteDayOpenings()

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

    // Staff sessions are never exported; a restore clears them because the
    // staff rows they reference are replaced wholesale.
    @Query("DELETE FROM staff_sessions")
    suspend fun deleteStaffSessions()

    @Query("DELETE FROM staff_permission_overrides")
    suspend fun deleteStaffPermissionOverrides()

    @Query("DELETE FROM role_permissions")
    suspend fun deleteRolePermissions()

    @Query("DELETE FROM staff")
    suspend fun deleteStaff()

    @Query("DELETE FROM roles")
    suspend fun deleteRoles()
}

