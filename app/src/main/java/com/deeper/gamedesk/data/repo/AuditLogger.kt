package com.deeper.gamedesk.data.repo

import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.AuditDao
import com.deeper.gamedesk.data.db.AuditEvent

object AuditAction {
    const val STATION_ADDED = "STATION_ADDED"
    const val STATION_ARCHIVED = "STATION_ARCHIVED"
    const val PRICING_CHANGED = "PRICING_CHANGED"
    const val SESSION_FINISHED = "SESSION_FINISHED"
    const val SESSION_AUTO_STOPPED = "SESSION_AUTO_STOPPED"
    const val DISCOUNT_APPLIED = "DISCOUNT_APPLIED"
    const val PAYMENT_ADDED = "PAYMENT_ADDED"
}

/** Writes the audit log. Call it inside the same transaction as the change it records. */
class AuditLogger(private val dao: AuditDao, private val time: TimeSource) {
    suspend fun log(
        action: String,
        entityType: String,
        entityId: Long?,
        detail: String? = null,
        operatorId: Long? = null,
    ) {
        dao.insert(
            AuditEvent(
                atWall = time.wallMillis(),
                operatorId = operatorId,
                action = action,
                entityType = entityType,
                entityId = entityId,
                detail = detail,
            ),
        )
    }
}
