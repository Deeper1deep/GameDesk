package com.deeper.gamedesk.data.repo

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.allowed
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import kotlinx.coroutines.flow.Flow

/** What the owner types in the add/edit station form. */
data class StationDraft(
    val number: Int,
    val name: String,
    val type: StationType,
    val hourlyRateMinor: Long,
    /** Null = use the shop default. */
    val roundingPolicy: RoundingPolicy?,
    /** Null = use the shop default. */
    val minimumChargeMinor: Long?,
    val status: StationStatus,
)

private fun StationDraft.isValid(): Boolean =
    number > 0 && name.isNotBlank() && hourlyRateMinor > 0 && (minimumChargeMinor == null || minimumChargeMinor >= 0)

class StationRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val syncPolicy: SyncRoleProvider? = null,
    private val auth: AuthSessionProvider? = null,
) {

    private val dao = db.stationDao()

    fun observeActive(): Flow<List<Station>> = dao.observeActive()

    suspend fun get(id: Long): Station? = dao.get(id)

    suspend fun add(draft: StationDraft): Outcome<Long> {
        syncPolicy.mirrorBlock()?.let { return it }
        // A new station carries its hourly rate, so adding one needs the pricing grant too.
        if (!auth.allowed(AppPermission.MANAGE_STATIONS) || !auth.allowed(AppPermission.MANAGE_STATION_PRICING)) {
            return Outcome.Fail(FailReason.UNAUTHORIZED)
        }
        if (!draft.isValid()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Long>> {
            if (dao.countWithNumber(draft.number, 0L) > 0) {
                return@withTransaction Outcome.Fail(FailReason.DUPLICATE_NUMBER)
            }
            val id = dao.insert(
                Station(
                    number = draft.number,
                    name = draft.name.trim(),
                    type = draft.type,
                    hourlyRateMinor = draft.hourlyRateMinor,
                    roundingPolicy = draft.roundingPolicy,
                    minimumChargeMinor = draft.minimumChargeMinor,
                    status = draft.status,
                    createdAtWall = time.wallMillis(),
                ),
            )
            audit.log(AuditAction.STATION_ADDED, "station", id, "number=${draft.number}")
            Outcome.Ok(id)
        }
    }

    suspend fun update(id: Long, draft: StationDraft): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.MANAGE_STATIONS)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (!draft.isValid()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return db.withTransaction<Outcome<Unit>> {
            val old = dao.get(id)
            if (old == null || old.archived) return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)

            // Pricing fields are guarded separately: a station can be renamed or put in maintenance
            // without the rate grant, but changing what customers are charged needs MANAGE_STATION_PRICING.
            val pricingTouched = old.hourlyRateMinor != draft.hourlyRateMinor ||
                old.roundingPolicy != draft.roundingPolicy ||
                old.minimumChargeMinor != draft.minimumChargeMinor
            if (pricingTouched && !auth.allowed(AppPermission.MANAGE_STATION_PRICING)) {
                return@withTransaction Outcome.Fail(FailReason.UNAUTHORIZED)
            }
            if (dao.countWithNumber(draft.number, id) > 0) {
                return@withTransaction Outcome.Fail(FailReason.DUPLICATE_NUMBER)
            }
            if (draft.status == StationStatus.MAINTENANCE && old.activeSessionId != null) {
                return@withTransaction Outcome.Fail(FailReason.STATION_BUSY)
            }
            dao.update(
                old.copy(
                    number = draft.number,
                    name = draft.name.trim(),
                    type = draft.type,
                    hourlyRateMinor = draft.hourlyRateMinor,
                    roundingPolicy = draft.roundingPolicy,
                    minimumChargeMinor = draft.minimumChargeMinor,
                    status = draft.status,
                ),
            )
            val pricingChanged = old.hourlyRateMinor != draft.hourlyRateMinor ||
                old.roundingPolicy != draft.roundingPolicy ||
                old.minimumChargeMinor != draft.minimumChargeMinor
            if (pricingChanged) {
                audit.log(
                    AuditAction.PRICING_CHANGED,
                    "station",
                    id,
                    "rate ${old.hourlyRateMinor}->${draft.hourlyRateMinor}; " +
                        "rounding ${old.roundingPolicy}->${draft.roundingPolicy}; " +
                        "minimum ${old.minimumChargeMinor}->${draft.minimumChargeMinor}",
                )
            }
            Outcome.Ok(Unit)
        }

    }

    /** Hides the station. Sessions and revenue recorded on it stay untouched. */
    suspend fun archive(id: Long): Outcome<Unit> = db.withTransaction<Outcome<Unit>> {
        val blocked = syncPolicy.mirrorBlock()
        if (blocked != null) return@withTransaction blocked
        if (!auth.allowed(AppPermission.MANAGE_STATIONS)) return@withTransaction Outcome.Fail(FailReason.UNAUTHORIZED)
        val station = dao.get(id)
        if (station == null || station.archived) return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
        if (station.activeSessionId != null) return@withTransaction Outcome.Fail(FailReason.STATION_BUSY)
        dao.update(station.copy(archived = true))
        audit.log(AuditAction.STATION_ARCHIVED, "station", id, "number=${station.number}")
        Outcome.Ok(Unit)
    }
}
