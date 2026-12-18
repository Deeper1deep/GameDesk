package com.deeper.gamedesk.data.repo

import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.auth.AuthSessionProvider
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
    const val PRODUCT_EDITED = "PRODUCT_EDITED"
    const val PRODUCT_ARCHIVED = "PRODUCT_ARCHIVED"
    const val PRODUCT_RESTORED = "PRODUCT_RESTORED"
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
    const val DAY_OPENED = "DAY_OPENED"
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
    const val STAFF_CREATED = "STAFF_CREATED"
    const val STAFF_UPDATED = "STAFF_UPDATED"
    const val STAFF_DEACTIVATED = "STAFF_DEACTIVATED"
    const val STAFF_REACTIVATED = "STAFF_REACTIVATED"
    const val STAFF_CREDENTIAL_RESET = "STAFF_CREDENTIAL_RESET"
    const val STAFF_SIGNED_IN = "STAFF_SIGNED_IN"
    const val STAFF_SIGNED_OUT = "STAFF_SIGNED_OUT"
    const val STAFF_MODE_ACTIVATED = "STAFF_MODE_ACTIVATED"
    const val SESSION_LOCKED = "SESSION_LOCKED"
    const val SESSION_UNLOCKED = "SESSION_UNLOCKED"
    const val SESSION_RESTORED = "SESSION_RESTORED"
    const val USER_SWITCHED = "USER_SWITCHED"
    const val QUICK_PIN_SET = "QUICK_PIN_SET"
    const val QUICK_PIN_REMOVED = "QUICK_PIN_REMOVED"
    const val LOCK_TIMEOUT_CHANGED = "LOCK_TIMEOUT_CHANGED"
    const val OWNER_RECOVERED = "OWNER_RECOVERED"
    const val STAFF_PERMISSION_CHANGED = "STAFF_PERMISSION_CHANGED"
    const val ROLE_PERMISSION_CHANGED = "ROLE_PERMISSION_CHANGED"
    const val SYNC_PAIRED = "SYNC_PAIRED"
    const val SYNC_COMPLETED = "SYNC_COMPLETED"
    const val SYNC_UNPAIRED = "SYNC_UNPAIRED"
}

/**
 * Writes the audit log. Call it inside the same transaction as the change it records.
 *
 * Attribution: [actorStaffId] is filled from the trusted [AuthSessionProvider]
 * on every entry — the signed-in staff member in staff mode, null in legacy
 * mode — so existing call sites gain attribution without passing an actor id
 * of their own (which a UI form must never be able to forge). A null provider
 * (tests constructing the logger directly) records null, as before v9.
 */
class AuditLogger(
    private val dao: AuditDao,
    private val time: TimeSource,
    private val auth: AuthSessionProvider? = null,
) {
    suspend fun log(
        action: String,
        entityType: String,
        entityId: Long?,
        detail: String? = null,
        operatorId: Long? = null,
        /**
         * Internal use by the authentication flows only: sign-in and recovery
         * record their entry in the same transaction that creates/ends the
         * session, before the provider state reflects it. Never pass this from
         * a UI form — attribution must come from the trusted session.
         */
        actorOverride: Long? = null,
    ) {
        dao.insert(
            AuditEvent(
                atWall = time.wallMillis(),
                operatorId = operatorId,
                action = action,
                entityType = entityType,
                entityId = entityId,
                detail = detail,
                actorStaffId = actorOverride ?: auth?.actorStaffId(),
            ),
        )
    }
}

