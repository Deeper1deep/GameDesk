package com.deeper.gamedesk.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CustomerDao {
    @Insert
    suspend fun insert(customer: Customer): Long

    @Update
    suspend fun update(customer: Customer)

    @Query("SELECT * FROM customers WHERE id = :id")
    suspend fun get(id: Long): Customer?

    /** Active customers, for the list and the session-start picker. */
    @Query("SELECT * FROM customers WHERE active = 1 ORDER BY name")
    fun observeActive(): Flow<List<Customer>>

    /**
     * Active customers whose name or phone contains [query]. `instr` is a plain
     * substring match, so a query containing `%` or `_` cannot widen the search.
     * An empty query matches every active customer.
     */
    @Query(
        "SELECT * FROM customers WHERE active = 1 AND " +
            "(instr(name, :query) > 0 OR instr(phone, :query) > 0) ORDER BY name",
    )
    fun search(query: String): Flow<List<Customer>>

    /**
     * Moves the points balance by [delta] (positive to award, negative to revoke or
     * spend), never below zero. The clamp is in SQL so a revoke cannot drive a
     * balance negative when the points were already spent. Returns rows affected.
     */
    @Query("UPDATE customers SET points = MAX(0, points + :delta) WHERE id = :id")
    suspend fun addPoints(id: Long, delta: Int): Int
}

/**
 * One query for both sides of a supplier's balance, so the balance can never be
 * computed two different ways. [balance][SupplierRepository.balance] is
 * [totalPurchases] minus [totalPayments]; both are zero when there is no history.
 */
data class SupplierTotals(val totalPurchases: Long, val totalPayments: Long)

/** One supplier row with its outstanding balance, for the list screen. */
data class SupplierRow(
    @androidx.room.Embedded val supplier: Supplier,
    val balance: Long,
)

@Dao
interface SupplierDao {
    @Insert
    suspend fun insert(supplier: Supplier): Long

    @Update
    suspend fun update(supplier: Supplier)

    /** Physical delete, used only when the supplier has no purchase or payment history. */
    @Query("DELETE FROM suppliers WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM suppliers WHERE id = :id")
    suspend fun get(id: Long): Supplier?

    @Query("SELECT * FROM suppliers WHERE id = :id")
    fun observeById(id: Long): Flow<Supplier?>

    /** Active suppliers, for the list and pickers. */
    @Query("SELECT * FROM suppliers WHERE isArchived = 0 ORDER BY name")
    fun observeActive(): Flow<List<Supplier>>

    /** Archived suppliers, for the archived list. Their history stays reachable. */
    @Query("SELECT * FROM suppliers WHERE isArchived = 1 ORDER BY name")
    fun observeArchived(): Flow<List<Supplier>>

    /**
     * Suppliers whose name or phone contains [query], in one archive state. `instr`
     * is a plain substring match, so a query containing `%` or `_` cannot widen the
     * search. An empty query matches every supplier in that state.
     */
    @Query(
        "SELECT * FROM suppliers WHERE isArchived = :archived AND " +
            "(instr(name, :query) > 0 OR instr(phone, :query) > 0) ORDER BY name",
    )
    fun search(query: String, archived: Boolean): Flow<List<Supplier>>

    /**
     * The same search with each supplier's outstanding balance attached, in one
     * query: total purchases minus total payments. The list screen reads this so
     * it never issues one balance query per row.
     */
    @Query(
        "SELECT s.*, (SELECT COALESCE(SUM(totalAmount), 0) FROM supplier_purchases WHERE supplierId = s.id) - " +
            "(SELECT COALESCE(SUM(amount), 0) FROM supplier_payments WHERE supplierId = s.id) AS balance " +
            "FROM suppliers s WHERE s.isArchived = :archived AND " +
            "(instr(s.name, :query) > 0 OR instr(s.phone, :query) > 0) ORDER BY s.name",
    )
    fun searchWithBalance(query: String, archived: Boolean): Flow<List<SupplierRow>>

    /** Both sides of the balance in one query; see [SupplierTotals]. */
    @Query(
        "SELECT (SELECT COALESCE(SUM(totalAmount), 0) FROM supplier_purchases WHERE supplierId = :supplierId) AS totalPurchases, " +
            "(SELECT COALESCE(SUM(amount), 0) FROM supplier_payments WHERE supplierId = :supplierId) AS totalPayments",
    )
    suspend fun totals(supplierId: Long): SupplierTotals

    /** Both sides of the balance, observed, for the details screen. */
    @Query(
        "SELECT (SELECT COALESCE(SUM(totalAmount), 0) FROM supplier_purchases WHERE supplierId = :supplierId) AS totalPurchases, " +
            "(SELECT COALESCE(SUM(amount), 0) FROM supplier_payments WHERE supplierId = :supplierId) AS totalPayments",
    )
    fun observeTotals(supplierId: Long): Flow<SupplierTotals>
}

@Dao
interface SupplierPurchaseDao {
    @Insert
    suspend fun insert(purchase: SupplierPurchase): Long

    /** Updates a purchase — used to keep [SupplierPurchase.paidAmount] in step with linked payments. */
    @Update
    suspend fun update(purchase: SupplierPurchase)

    @Insert
    suspend fun insertItems(items: List<SupplierPurchaseItem>)

    @Query("SELECT * FROM supplier_purchases WHERE id = :id")
    suspend fun get(id: Long): SupplierPurchase?

    /** Item count per purchase, for the details screen's history rows. */
    @androidx.room.MapInfo(keyColumn = "purchaseId", valueColumn = "count")
    @Query("SELECT purchaseId, COUNT(*) AS count FROM supplier_purchase_items GROUP BY purchaseId")
    fun itemCounts(): Flow<Map<Long, Int>>

    @Query("SELECT * FROM supplier_purchase_items WHERE purchaseId = :purchaseId ORDER BY id")
    suspend fun itemsOf(purchaseId: Long): List<SupplierPurchaseItem>

    /** Newest purchase first, for the supplier's history. */
    @Query("SELECT * FROM supplier_purchases WHERE supplierId = :supplierId ORDER BY purchaseDate DESC, id DESC")
    fun observeForSupplier(supplierId: Long): Flow<List<SupplierPurchase>>

    @Query("SELECT COUNT(*) FROM supplier_purchases WHERE supplierId = :supplierId")
    suspend fun countForSupplier(supplierId: Long): Int
}

@Dao
interface SupplierPaymentDao {
    @Insert
    suspend fun insert(payment: SupplierPayment): Long

    @Query("SELECT * FROM supplier_payments WHERE id = :id")
    suspend fun get(id: Long): SupplierPayment?

    /** Newest payment first, for the supplier's history. */
    @Query("SELECT * FROM supplier_payments WHERE supplierId = :supplierId ORDER BY paymentDate DESC, id DESC")
    fun observeForSupplier(supplierId: Long): Flow<List<SupplierPayment>>

    @Query("SELECT * FROM supplier_payments WHERE purchaseId = :purchaseId ORDER BY paymentDate DESC, id DESC")
    suspend fun paymentsForPurchase(purchaseId: Long): List<SupplierPayment>

    @Query("SELECT COUNT(*) FROM supplier_payments WHERE supplierId = :supplierId")
    suspend fun countForSupplier(supplierId: Long): Int
}

@Dao
interface SettingsDao {
    @Query("SELECT * FROM shop_settings WHERE id = 1")
    fun observe(): Flow<ShopSettings?>

    @Query("SELECT * FROM shop_settings WHERE id = 1")
    suspend fun get(): ShopSettings?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(settings: ShopSettings)
}

@Dao
interface StationDao {
    @Query("SELECT * FROM stations WHERE archived = 0 ORDER BY number")
    fun observeActive(): Flow<List<Station>>

    @Query("SELECT * FROM stations WHERE id = :id")
    suspend fun get(id: Long): Station?

    @Insert
    suspend fun insert(station: Station): Long

    @Update
    suspend fun update(station: Station)

    @Query("SELECT COUNT(*) FROM stations WHERE archived = 0 AND number = :number AND id != :exceptId")
    suspend fun countWithNumber(number: Int, exceptId: Long): Int

    /** Atomically takes the station for a session. Returns 1 if taken, 0 if it was already taken. */
    @Query("UPDATE stations SET activeSessionId = :sessionId WHERE id = :stationId AND activeSessionId IS NULL")
    suspend fun claim(stationId: Long, sessionId: Long): Int

    @Query("UPDATE stations SET activeSessionId = NULL WHERE id = :stationId AND activeSessionId = :sessionId")
    suspend fun release(stationId: Long, sessionId: Long): Int
}

@Dao
interface SessionDao {
    @Insert
    suspend fun insert(session: Session): Long

    @Update
    suspend fun update(session: Session)

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun get(id: Long): Session?

    @Query("SELECT * FROM sessions WHERE status != 'COMPLETED' ORDER BY startedAtWall")
    fun observeOpen(): Flow<List<Session>>

    @Query(
        "SELECT COALESCE(SUM(totalMinor), 0) FROM sessions " +
            "WHERE status = 'COMPLETED' AND endedAtWall >= :fromWall AND endedAtWall < :toWall",
    )
    fun observeRevenueBetween(fromWall: Long, toWall: Long): Flow<Long>

    @Insert
    suspend fun insertPause(pause: SessionPause): Long

    @Query("UPDATE session_pauses SET resumedAtWall = :at WHERE sessionId = :sessionId AND resumedAtWall IS NULL")
    suspend fun closeOpenPause(sessionId: Long, at: Long)

    @Query("SELECT * FROM session_pauses WHERE sessionId = :sessionId ORDER BY id")
    suspend fun pausesOf(sessionId: Long): List<SessionPause>
}

/** Total of the active (not voided) product lines of one open session. */
data class SessionItemsTotal(val sessionId: Long, val totalMinor: Long)

@Dao
interface SessionItemDao {
    @Insert
    suspend fun insert(item: SessionItem): Long

    @Update
    suspend fun update(item: SessionItem)

    @Query("SELECT * FROM session_items WHERE id = :id")
    suspend fun get(id: Long): SessionItem?

    @Query("SELECT * FROM session_items WHERE sessionId = :sessionId ORDER BY id")
    fun observeFor(sessionId: Long): Flow<List<SessionItem>>

    @Query("SELECT * FROM session_items WHERE sessionId = :sessionId ORDER BY id")
    suspend fun listFor(sessionId: Long): List<SessionItem>

    @Query(
        "SELECT COALESCE(SUM(unitPriceMinor * quantity), 0) FROM session_items " +
            "WHERE sessionId = :sessionId AND voidedAtWall IS NULL",
    )
    suspend fun activeTotal(sessionId: Long): Long

    @Query(
        "SELECT sessionId, COALESCE(SUM(unitPriceMinor * quantity), 0) AS totalMinor FROM session_items " +
            "WHERE voidedAtWall IS NULL AND sessionId IN (SELECT id FROM sessions WHERE status != 'COMPLETED') " +
            "GROUP BY sessionId",
    )
    fun observeOpenTotals(): Flow<List<SessionItemsTotal>>
}

@Dao
interface PaymentDao {
    /** Returns -1 when a payment with the same idempotency key already exists. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(payment: Payment): Long

    @Update
    suspend fun update(payment: Payment)

    @Query("SELECT * FROM payments WHERE id = :id")
    suspend fun get(id: Long): Payment?

    @Query("SELECT * FROM payments WHERE idempotencyKey = :key LIMIT 1")
    suspend fun findByKey(key: String): Payment?

    // Tips do not pay down the bill: only the net portion (amount - tip) counts as paid.
    @Query("SELECT COALESCE(SUM(amountMinor - tipMinor), 0) FROM payments WHERE sessionId = :sessionId AND voidedAtWall IS NULL")
    suspend fun paidForSession(sessionId: Long): Long

    @Query("SELECT COUNT(*) FROM payments WHERE sessionId = :sessionId AND voidedAtWall IS NULL")
    suspend fun countForSession(sessionId: Long): Int

    @Query("SELECT COALESCE(SUM(amountMinor), 0) FROM payments WHERE saleId = :saleId AND voidedAtWall IS NULL")
    suspend fun paidForSale(saleId: Long): Long

    @Query("SELECT COUNT(*) FROM payments WHERE saleId = :saleId AND voidedAtWall IS NULL")
    suspend fun countForSale(saleId: Long): Int

    @Query("SELECT * FROM payments WHERE saleId = :saleId AND voidedAtWall IS NULL")
    suspend fun activeForSale(saleId: Long): List<Payment>

    @Query("SELECT * FROM payments WHERE sessionId = :sessionId AND voidedAtWall IS NULL")
    suspend fun activeForSession(sessionId: Long): List<Payment>

    @Query(
        "SELECT COALESCE(SUM(amountMinor), 0) FROM payments " +
            "WHERE paidAtWall >= :fromWall AND paidAtWall < :toWall AND voidedAtWall IS NULL",
    )
    fun observeCollectedBetween(fromWall: Long, toWall: Long): Flow<Long>
}

@Dao
interface AuditDao {
    @Insert
    suspend fun insert(event: AuditEvent): Long

    @Query("SELECT * FROM audit_events ORDER BY id")
    suspend fun all(): List<AuditEvent>

    /** The most recent events first, for the audit-log viewer in settings. */
    @Query("SELECT * FROM audit_events ORDER BY id DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<AuditEvent>>
}
