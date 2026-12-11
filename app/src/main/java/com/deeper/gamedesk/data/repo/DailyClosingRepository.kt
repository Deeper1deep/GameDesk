package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.allowed
import com.deeper.gamedesk.data.db.DailyClosing
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow

/**
 * End-of-day closing. A closing records what the system expected, what the owner counted in the
 * drawer and the difference.
 *
 * Closing policy (final vs partial):
 *  - FINAL closing: the only kind the app records. Only a day that is over can be closed
 *    ([date] before today); closing today is refused while the day is still in progress, and
 *    a future date is refused. A final closing is immutable: it is written once and never
 *    edited in place.
 *  - PARTIAL closing: does not exist as a stored record. A mid-day cash check is just a live
 *    preview ([preview]) — it is never stored and never called a closing.
 *  - REOPEN: the only way to change a closing is [reopen], which removes it (the original
 *    stays in the audit log) so the day can be closed again with corrected figures. Nothing
 *    may be posted into a closed day — sessions, payments, sales and expenses (including
 *    backdated expenses) are refused while the day is closed — until it is reopened.
 */
class DailyClosingRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val reports: ReportRepository,
    private val auth: AuthSessionProvider? = null,
    private val syncPolicy: SyncRoleProvider? = null,
) {
    private val dao = db.closingDao()

    fun observeAll(): Flow<List<DailyClosing>> = dao.observeAll()

    suspend fun forDate(date: LocalDate): DailyClosing? = dao.forDate(date.toString())

    /**
     * The figures a closing of [date] would record right now. Used to preview before
     * confirming. Part of closing, so it requires DAY_CLOSING; the figures come from
     * the ungated internal computation, since the closing check already ran.
     */
    suspend fun preview(date: LocalDate, zone: ZoneId): Outcome<PeriodReport> {
        if (!auth.allowed(AppPermission.DAY_CLOSING)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        return Outcome.Ok(
            reports.reportInternal(BusinessDay.startOf(date, zone), BusinessDay.endExclusiveOf(date, zone)),
        )
    }

    /**
     * Records the final closing of a day that is over. Today is refused while it is still in
     * progress: its figures are incomplete and would go stale within the hour. A day can only
     * be closed once; use [reopen] to correct one.
     */
    suspend fun close(date: LocalDate, zone: ZoneId, actualCash: Money, note: String?): Outcome<DailyClosing> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.DAY_CLOSING)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (actualCash.isNegative) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<DailyClosing>> {
            val today = BusinessDay.dateOf(time.wallMillis(), zone)
            if (!date.isBefore(today)) return@withTransaction Outcome.Fail(FailReason.INVALID_INPUT)
            if (dao.forDate(date.toString()) != null) return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)

            val report = reports.reportInternal(
                BusinessDay.startOf(date, zone), BusinessDay.endExclusiveOf(date, zone),
            )
            // The float the drawer started the day with, when it was recorded. A day with
            // no recorded float reads 0, which is exactly the pre-float formula.
            val openingCashMinor = db.dayOpeningDao().forDate(date.toString())?.openingCashMinor ?: 0L
            val expected = report.expectedCash + Money(openingCashMinor)
            val closing = DailyClosing(
                businessDate = date.toString(),
                closedAtWall = time.wallMillis(),
                playRevenueMinor = report.playRevenue.minor,
                itemsRevenueMinor = report.productsRevenue.minor,
                totalSalesMinor = report.totalSales.minor,
                collectedMinor = report.collected.minor,
                collectedCashMinor = report.collectedCash.minor,
                expensesMinor = report.expenses.minor,
                openingCashMinor = openingCashMinor,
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

    /**
     * Reopens a closed day so it can be corrected: removes the closing (the original closing
     * stays in the audit log with its figures) and the day takes postings again until it is
     * closed anew. A day that was never closed cannot be reopened.
     */
    suspend fun reopen(date: LocalDate, note: String? = null): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.DAY_CLOSING)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        return db.withTransaction<Outcome<Unit>> {
            val closing = dao.forDate(date.toString())
                ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            dao.delete(closing)
            audit.log(
                AuditAction.DAY_REOPENED,
                "daily_closing",
                closing.id,
                "date=$date; expected=${closing.expectedCashMinor}; actual=${closing.actualCashMinor}; " +
                    "difference=${closing.differenceMinor}" + (note?.let { "; note=$it" } ?: ""),
            )
            Outcome.Ok(Unit)
        }
    }
}

