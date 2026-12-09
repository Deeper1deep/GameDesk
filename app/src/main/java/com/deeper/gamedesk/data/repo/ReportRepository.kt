package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.DebtRow
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.ProductSold
import com.deeper.gamedesk.data.db.StationPerformance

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

    suspend fun topProducts(fromWall: Long, toWall: Long, limit: Int = 10): List<ProductSold> =
        dao.topProducts(fromWall, toWall, limit)

    /** Everything still owed to the shop, newest first. */
    suspend fun debts(): List<DebtRow> = dao.debts()
}
