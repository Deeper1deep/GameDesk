package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.DailyClosing
import com.deeper.gamedesk.data.db.GameDeskDatabase
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow

/**
 * End-of-day closing. A closing records what the system expected, what the owner counted in the
 * drawer and the difference. It is written once and there is no way to edit it: the API has no
 * update. A day can only be closed once, and never before it is over (a future date is refused).
 */
class DailyClosingRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val reports: ReportRepository,
) {
    private val dao = db.closingDao()

    fun observeAll(): Flow<List<DailyClosing>> = dao.observeAll()

    suspend fun forDate(date: LocalDate): DailyClosing? = dao.forDate(date.toString())

    /** The figures a closing of [date] would record right now. Used to preview before confirming. */
    suspend fun preview(date: LocalDate, zone: ZoneId): PeriodReport =
        reports.report(BusinessDay.startOf(date, zone), BusinessDay.endExclusiveOf(date, zone))

    suspend fun close(date: LocalDate, zone: ZoneId, actualCash: Money, note: String?): Outcome<DailyClosing> {
        if (actualCash.isNegative) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<DailyClosing>> {
            val today = BusinessDay.dateOf(time.wallMillis(), zone)
            if (date.isAfter(today)) return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
            if (dao.forDate(date.toString()) != null) return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)

            val report = preview(date, zone)
            val expected = report.expectedCash
            val closing = DailyClosing(
                businessDate = date.toString(),
                closedAtWall = time.wallMillis(),
                playRevenueMinor = report.playRevenue.minor,
                itemsRevenueMinor = report.productsRevenue.minor,
                totalSalesMinor = report.totalSales.minor,
                collectedMinor = report.collected.minor,
                collectedCashMinor = report.collectedCash.minor,
                expensesMinor = report.expenses.minor,
                outstandingMinor = report.outstanding.minor,
                sessionsCount = report.sessionsCount,
                expectedCashMinor = expected.minor,
                actualCashMinor = actualCash.minor,
                differenceMinor = (actualCash - expected).minor,
                note = note?.trim()?.takeIf { it.isNotEmpty() },
            )
            val id = dao.insert(closing)
            audit.log(
                AuditAction.DAY_CLOSED,
                "daily_closing",
                id,
                "date=$date; expected=${expected.minor}; actual=${actualCash.minor}; " +
                    "difference=${closing.differenceMinor}",
            )
            Outcome.Ok(closing.copy(id = id))
        }
    }
}
