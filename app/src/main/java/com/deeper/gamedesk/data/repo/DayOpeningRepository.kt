package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.allowed
import com.deeper.gamedesk.data.db.DayOpening
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

/**
 * The cash the drawer starts a business day with.
 *
 * One figure per business date, recorded when the day is opened. It belongs to that day only:
 * nothing carries over automatically, so yesterday's float can never be read as today's. A day
 * with no record is a day whose float was not entered — [openingCashMinor] answers 0 for it and
 * the closing then behaves exactly as it did before floats existed. Recording it again for the
 * same day replaces the figure (a mistyped amount in the morning must be fixable) until the day is
 * closed, and every write is audited, with the figure it replaced, in the same transaction.
 */
class DayOpeningRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val auth: AuthSessionProvider? = null,
    private val syncPolicy: SyncRoleProvider? = null,
) {
    private val dao = db.dayOpeningDao()

    fun observe(date: LocalDate): Flow<DayOpening?> = dao.observe(date.toString())

    suspend fun get(date: LocalDate): DayOpening? = dao.forDate(date.toString())

    /** The float recorded for [date] in piastres, or 0 when the day was never opened. */
    suspend fun openingCashMinor(date: LocalDate): Long =
        dao.forDate(date.toString())?.openingCashMinor ?: 0L

    /**
     * Records the float for [date]. Replaces an earlier figure for the same day, but never for a
     * day that has been closed: the closing keeps a snapshot of the float it was computed from, and
     * changing the record underneath it would leave the two disagreeing. A closed day must first be
     * reopened ([DailyClosingRepository.reopen], itself audited); closing it again takes a fresh
     * snapshot of whatever float stands then. Fails with [FailReason.ALREADY_CLOSED] otherwise.
     */
    suspend fun setOpeningCash(date: LocalDate, cash: Money): Outcome<DayOpening> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.DAY_CLOSING)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (cash.isNegative) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<DayOpening>> {
            if (db.closingDao().forDate(date.toString()) != null) {
                return@withTransaction Outcome.Fail(FailReason.ALREADY_CLOSED)
            }
            val previous = dao.forDate(date.toString())
            val opening = DayOpening(
                businessDate = date.toString(),
                openingCashMinor = cash.minor,
                recordedAtWall = time.wallMillis(),
            )
            dao.upsert(opening)
            audit.log(
                AuditAction.DAY_OPENED,
                "day_opening",
                null,
                "date=$date; opening=${cash.minor}; previous=${previous?.openingCashMinor ?: "none"}",
            )
            Outcome.Ok(opening)
        }
    }
}
