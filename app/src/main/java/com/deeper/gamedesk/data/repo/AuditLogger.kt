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
    const val SESSION_EXTENDED = "SESSION_EXTENDED"
    const val DISCOUNT_APPLIED = "DISCOUNT_APPLIED"
    const val PAYMENT_ADDED = "PAYMENT_ADDED"
    const val PAYMENT_VOIDED = "PAYMENT_VOIDED"
    const val PRODUCT_ADDED = "PRODUCT_ADDED"
    const val PRODUCT_PRICE_CHANGED = "PRODUCT_PRICE_CHANGED"
    const val STOCK_ADJUSTED = "STOCK_ADJUSTED"
    const val STOCK_RESTORE_SKIPPED = "STOCK_RESTORE_SKIPPED"
    const val SESSION_ITEM_VOIDED = "SESSION_ITEM_VOIDED"
    const val SALE_VOIDED = "SALE_VOIDED"
    const val EXPENSE_ADDED = "EXPENSE_ADDED"
    const val EXPENSE_EDITED = "EXPENSE_EDITED"
    const val EXPENSE_VOIDED = "EXPENSE_VOIDED"
    const val DAY_CLOSED = "DAY_CLOSED"
    const val DAY_REOPENED = "DAY_REOPENED"
    const val SETTINGS_CHANGED = "SETTINGS_CHANGED"
    const val PIN_CHANGED = "PIN_CHANGED"
    const val BACKUP_EXPORTED = "BACKUP_EXPORTED"
    const val BACKUP_RESTORED = "BACKUP_RESTORED"
    const val CUSTOMER_ADDED = "CUSTOMER_ADDED"
    const val CUSTOMER_EDITED = "CUSTOMER_EDITED"
    const val CUSTOMER_ARCHIVED = "CUSTOMER_ARCHIVED"
    const val POINTS_ADDED = "POINTS_ADDED"
    const val POINTS_SPENT = "POINTS_SPENT"
    const val SUPPLIER_ADDED = "SUPPLIER_ADDED"
    const val SUPPLIER_EDITED = "SUPPLIER_EDITED"
    const val SUPPLIER_ARCHIVED = "SUPPLIER_ARCHIVED"
    const val SUPPLIER_DELETED = "SUPPLIER_DELETED"
    const val SUPPLIER_PURCHASE_RECORDED = "SUPPLIER_PURCHASE_RECORDED"
    const val SUPPLIER_PAYMENT_RECORDED = "SUPPLIER_PAYMENT_RECORDED"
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
