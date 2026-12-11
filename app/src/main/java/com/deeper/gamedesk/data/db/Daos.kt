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
