package com.deeper.gamedesk.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class SessionsAggregate(
    val sessionsCount: Int,
    val playMinor: Long,
    val totalMinor: Long,
    val discountMinor: Long,
    val activeMillis: Long,
)

data class SalesAggregate(val salesCount: Int, val totalMinor: Long, val discountMinor: Long)

data class MethodTotal(val method: PaymentMethod, val totalMinor: Long)

data class StationPerformance(
    val stationId: Long,
    val number: Int,
    val name: String,
    val sessionsCount: Int,
    val activeMillis: Long,
    val revenueMinor: Long,
)

data class ProductSold(val name: String, val quantity: Int, val amountMinor: Long)

/** A finished session or a sale that is not fully paid. [kind] is "SESSION" or "SALE". */
data class DebtRow(
    val kind: String,
    val id: Long,
    val customerName: String?,
    val atWall: Long,
    val totalMinor: Long,
    val paidMinor: Long,
)

/** One recorded (not voided) payment, newest first, with where it came from. */
data class RecentPayment(
    val id: Long,
    val amountMinor: Long,
    val method: PaymentMethod,
    val paidAtWall: Long,
    /** The device of a session payment; null for a stand-alone sale. */
    val stationName: String?,
    val customerName: String?,
)

@Dao
interface ReportDao {
    @Query(
        "SELECT p.id AS id, p.amountMinor AS amountMinor, p.method AS method, p.paidAtWall AS paidAtWall, " +
            "st.name AS stationName, COALESCE(s.customerName, a.customerName) AS customerName FROM payments p " +
            "LEFT JOIN sessions s ON s.id = p.sessionId LEFT JOIN stations st ON st.id = s.stationId " +
            "LEFT JOIN sales a ON a.id = p.saleId " +
            "WHERE p.voidedAtWall IS NULL ORDER BY p.paidAtWall DESC, p.id DESC LIMIT :limit",
    )
    suspend fun recentPayments(limit: Int): List<RecentPayment>

    @Query(
        "SELECT COUNT(*) AS sessionsCount, COALESCE(SUM(playChargeMinor), 0) AS playMinor, " +
            "COALESCE(SUM(totalMinor), 0) AS totalMinor, COALESCE(SUM(discountMinor), 0) AS discountMinor, " +
            "COALESCE(SUM(accumulatedMillis), 0) AS activeMillis FROM sessions " +
            "WHERE status = 'COMPLETED' AND endedAtWall >= :fromWall AND endedAtWall < :toWall",
    )
    suspend fun sessionsAggregate(fromWall: Long, toWall: Long): SessionsAggregate

    @Query(
        "SELECT COUNT(*) AS salesCount, COALESCE(SUM(totalMinor), 0) AS totalMinor, " +
            "COALESCE(SUM(discountMinor), 0) AS discountMinor FROM sales " +
            "WHERE status = 'COMPLETED' AND createdAtWall >= :fromWall AND createdAtWall < :toWall",
    )
    suspend fun salesAggregate(fromWall: Long, toWall: Long): SalesAggregate

    @Query(
        "SELECT method, COALESCE(SUM(amountMinor), 0) AS totalMinor FROM payments " +
            "WHERE paidAtWall >= :fromWall AND paidAtWall < :toWall AND voidedAtWall IS NULL GROUP BY method",
    )
    suspend fun collectedByMethod(fromWall: Long, toWall: Long): List<MethodTotal>

    // Tips do not pay down the bill: the paid part of a session payment is amount - tip.
    // Each session's outstanding is clamped at >= 0 before summing (S5): a legacy
    // overpayment on one session must not drag down the others' outstanding.
    @Query(
        "SELECT COALESCE(SUM(MAX(s.totalMinor - COALESCE((SELECT SUM(p.amountMinor - p.tipMinor) FROM payments p " +
            "WHERE p.sessionId = s.id AND p.voidedAtWall IS NULL), 0), 0)), 0) FROM sessions s " +
            "WHERE s.status = 'COMPLETED' AND s.endedAtWall >= :fromWall AND s.endedAtWall < :toWall",
    )
    suspend fun outstandingOnSessions(fromWall: Long, toWall: Long): Long

    @Query(
        "SELECT COALESCE(SUM(MAX(a.totalMinor - COALESCE((SELECT SUM(p.amountMinor) FROM payments p " +
            "WHERE p.saleId = a.id AND p.voidedAtWall IS NULL), 0), 0)), 0) FROM sales a " +
            "WHERE a.status = 'COMPLETED' AND a.createdAtWall >= :fromWall AND a.createdAtWall < :toWall",
    )
    suspend fun outstandingOnSales(fromWall: Long, toWall: Long): Long

    /** Tips customers left in the period (change they chose not to take back). */
    @Query(
        "SELECT COALESCE(SUM(tipMinor), 0) FROM payments " +
            "WHERE paidAtWall >= :fromWall AND paidAtWall < :toWall AND voidedAtWall IS NULL",
    )
    suspend fun tipsBetween(fromWall: Long, toWall: Long): Long

    @Query(
        "SELECT COALESCE(SUM(amountMinor), 0) FROM expenses " +
            "WHERE voidedAtWall IS NULL AND spentAtWall >= :fromWall AND spentAtWall < :toWall",
    )
    suspend fun expensesTotal(fromWall: Long, toWall: Long): Long

    @Query("SELECT COUNT(*) FROM sessions WHERE status != 'COMPLETED'")
    suspend fun openSessionsCount(): Int

    @Query(
        "SELECT st.id AS stationId, st.number AS number, st.name AS name, COUNT(s.id) AS sessionsCount, " +
            "COALESCE(SUM(s.accumulatedMillis), 0) AS activeMillis, COALESCE(SUM(s.totalMinor), 0) AS revenueMinor " +
            "FROM sessions s JOIN stations st ON st.id = s.stationId " +
            "WHERE s.status = 'COMPLETED' AND s.endedAtWall >= :fromWall AND s.endedAtWall < :toWall " +
            "GROUP BY st.id ORDER BY revenueMinor DESC",
    )
    suspend fun stationPerformance(fromWall: Long, toWall: Long): List<StationPerformance>

    /** Units sold, from session lines (by the time they were added) and stand-alone sales. */
    @Query(
        "SELECT name, SUM(quantity) AS quantity, SUM(amount) AS amountMinor FROM (" +
            "SELECT productName AS name, quantity AS quantity, unitPriceMinor * quantity AS amount FROM session_items " +
            "WHERE voidedAtWall IS NULL AND addedAtWall >= :fromWall AND addedAtWall < :toWall " +
            "UNION ALL " +
            "SELECT si.productName, si.quantity, si.unitPriceMinor * si.quantity FROM sale_items si " +
            "JOIN sales a ON a.id = si.saleId " +
            "WHERE a.status = 'COMPLETED' AND a.createdAtWall >= :fromWall AND a.createdAtWall < :toWall" +
            ") GROUP BY name ORDER BY quantity DESC, amountMinor DESC LIMIT :limit",
    )
    suspend fun topProducts(fromWall: Long, toWall: Long, limit: Int): List<ProductSold>

    // The bill-applied part of a session payment is amount - tip: a tip never pays the bill,
    // so it must not count as paid here either (same as paidForSession/outstandingOnSessions).
    @Query(
        "SELECT * FROM (" +
            "SELECT 'SESSION' AS kind, s.id AS id, s.customerName AS customerName, s.endedAtWall AS atWall, " +
            "s.totalMinor AS totalMinor, COALESCE((SELECT SUM(p.amountMinor - p.tipMinor) FROM payments p " +
            "WHERE p.sessionId = s.id AND p.voidedAtWall IS NULL), 0) AS paidMinor " +
            "FROM sessions s WHERE s.status = 'COMPLETED' " +
            "UNION ALL " +
            "SELECT 'SALE', a.id, a.customerName, a.createdAtWall, a.totalMinor, " +
            "COALESCE((SELECT SUM(p.amountMinor) FROM payments p WHERE p.saleId = a.id AND p.voidedAtWall IS NULL), 0) " +
            "FROM sales a WHERE a.status = 'COMPLETED'" +
            ") WHERE totalMinor > paidMinor ORDER BY atWall DESC",
    )
    suspend fun debts(): List<DebtRow>
}

@Dao
interface ClosingDao {
    @Insert
    suspend fun insert(closing: DailyClosing): Long

    /** Removes a closing so the day can be closed again (reopen). The audit log keeps the record. */
    @Delete
    suspend fun delete(closing: DailyClosing)

    @Query("SELECT * FROM daily_closings WHERE businessDate = :date")
    suspend fun forDate(date: String): DailyClosing?

    @Query("SELECT * FROM daily_closings ORDER BY businessDate DESC")
    fun observeAll(): Flow<List<DailyClosing>>
}

@Dao
interface DayOpeningDao {
    /** One float per day: recording it again replaces the figure for that same day. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(opening: DayOpening)

    @Query("SELECT * FROM day_openings WHERE businessDate = :date")
    suspend fun forDate(date: String): DayOpening?

    @Query("SELECT * FROM day_openings WHERE businessDate = :date")
    fun observe(date: String): Flow<DayOpening?>
}
