package com.deeper.gamedesk.data.repo

import androidx.room.invalidationTrackerFlow
import androidx.room.withTransaction
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.DebtRow
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.ProductSold
import com.deeper.gamedesk.data.db.StationPerformance
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Read-only reporting. One function serves every period (day, week, month, custom range): the
 * caller passes the time range, so the daily, weekly and monthly reports can never disagree.
 */
class ReportRepository(private val db: GameDeskDatabase) {
    private val dao = db.reportDao()

    /** All the figures of one period, read in a single transaction so they are consistent. */
    suspend fun report(fromWall: Long, toWall: Long): PeriodReport = db.withTransaction {
        val sessions = dao.sessionsAggregate(fromWall, toWall)
        val sales = dao.salesAggregate(fromWall, toWall)
        val collected = dao.collectedByMethod(fromWall, toWall).associate { it.method to Money(it.totalMinor) }
        PeriodReport(
            fromWall = fromWall,
            toWall = toWall,
            sessionsCount = sessions.sessionsCount,
            activeMillis = sessions.activeMillis,
            playRevenue = Money(sessions.playMinor),
            // A session's total is play + products - discount, so the products are what is left.
            sessionItemsRevenue = Money(sessions.totalMinor + sessions.discountMinor - sessions.playMinor),
            sessionDiscounts = Money(sessions.discountMinor),
            salesCount = sales.salesCount,
            salesGross = Money(sales.totalMinor + sales.discountMinor),
            salesDiscounts = Money(sales.discountMinor),
            collectedByMethod = collected,
            tips = Money(dao.tipsBetween(fromWall, toWall)),
            outstanding = Money(dao.outstandingOnSessions(fromWall, toWall) + dao.outstandingOnSales(fromWall, toWall)),
            expenses = Money(dao.expensesTotal(fromWall, toWall)),
            openSessions = dao.openSessionsCount(),
        )
    }

    /** Sessions, play time and revenue per station (archived stations included, history is kept). */
    suspend fun stationPerformance(fromWall: Long, toWall: Long): List<StationPerformance> =
        dao.stationPerformance(fromWall, toWall)

    /**
     * Emits immediately, then whenever any table the reports read changes, so the Reports
     * screen re-reads on real changes instead of polling. The tables are exactly the ones
     * the queries above touch: sessions, sales, payments, expenses, session_items,
     * sale_items and stations. Daily closings are already observed separately
     * ([DailyClosingRepository.observeAll]), and topProducts reads the product name off
     * the item rows, not the products table.
     */
    fun observeChanges(): Flow<Unit> = db.invalidationTrackerFlow(
        "sessions",
        "sales",
        "payments",
        "expenses",
        "session_items",
        "sale_items",
        "stations",
    ).map { }

    suspend fun topProducts(fromWall: Long, toWall: Long, limit: Int = 10): List<ProductSold> =
        dao.topProducts(fromWall, toWall, limit)

    /** Everything still owed to the shop, newest first. */
    suspend fun debts(): List<DebtRow> = dao.debts()
}
