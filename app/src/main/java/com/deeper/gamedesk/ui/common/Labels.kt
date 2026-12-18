package com.deeper.gamedesk.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.AuditAction

@Composable
fun StationType.label(): String = when (this) {
    StationType.PS3 -> "PS3"
    StationType.PS4 -> "PS4"
    StationType.PS5 -> "PS5"
    StationType.XBOX -> "Xbox"
    StationType.PC -> "PC"
    StationType.OTHER -> stringResource(R.string.type_other)
}

/** A null policy means "use the shop default". */
@Composable
fun RoundingPolicy?.label(): String = when (this) {
    null -> stringResource(R.string.rounding_shop_default)
    RoundingPolicy.PER_MINUTE_NEAREST -> stringResource(R.string.rounding_nearest_minute)
    RoundingPolicy.PER_MINUTE_UP -> stringResource(R.string.rounding_up_minute)
    RoundingPolicy.UP_15_MIN -> stringResource(R.string.rounding_15)
    RoundingPolicy.UP_30_MIN -> stringResource(R.string.rounding_30)
    RoundingPolicy.UP_60_MIN -> stringResource(R.string.rounding_60)
}

/** An audit action constant as a short Arabic label; unknown actions show as recorded. */
@Composable
fun String.auditLabel(): String = when (this) {
    AuditAction.STATION_ADDED -> stringResource(R.string.audit_station_added)
    AuditAction.STATION_ARCHIVED -> stringResource(R.string.audit_station_archived)
    AuditAction.PRICING_CHANGED -> stringResource(R.string.audit_pricing_changed)
    AuditAction.SESSION_FINISHED -> stringResource(R.string.audit_session_finished)
    AuditAction.SESSION_AUTO_STOPPED -> stringResource(R.string.audit_session_auto_stopped)
    AuditAction.DISCOUNT_APPLIED -> stringResource(R.string.audit_discount_applied)
    AuditAction.PAYMENT_ADDED -> stringResource(R.string.audit_payment_added)
    AuditAction.PRODUCT_ADDED -> stringResource(R.string.audit_product_added)
    AuditAction.PRODUCT_PRICE_CHANGED -> stringResource(R.string.audit_product_price_changed)
    AuditAction.SESSION_LOCKED -> stringResource(R.string.audit_session_locked)
    AuditAction.SESSION_UNLOCKED -> stringResource(R.string.audit_session_unlocked)
    AuditAction.SESSION_RESTORED -> stringResource(R.string.audit_session_restored)
    AuditAction.USER_SWITCHED -> stringResource(R.string.audit_user_switched)
    AuditAction.QUICK_PIN_SET -> stringResource(R.string.audit_quick_pin_set)
    AuditAction.QUICK_PIN_REMOVED -> stringResource(R.string.audit_quick_pin_removed)
    AuditAction.LOCK_TIMEOUT_CHANGED -> stringResource(R.string.audit_lock_timeout_changed)
    AuditAction.PRODUCT_EDITED -> stringResource(R.string.audit_product_edited)
    AuditAction.PRODUCT_ARCHIVED -> stringResource(R.string.audit_product_archived)
    AuditAction.PRODUCT_RESTORED -> stringResource(R.string.audit_product_restored)
    AuditAction.STOCK_ADJUSTED -> stringResource(R.string.audit_stock_adjusted)
    AuditAction.SESSION_ITEM_VOIDED -> stringResource(R.string.audit_session_item_voided)
    AuditAction.SALE_VOIDED -> stringResource(R.string.audit_sale_voided)
    AuditAction.EXPENSE_ADDED -> stringResource(R.string.audit_expense_added)
    AuditAction.EXPENSE_EDITED -> stringResource(R.string.audit_expense_edited)
    AuditAction.EXPENSE_VOIDED -> stringResource(R.string.audit_expense_voided)
    AuditAction.DAY_CLOSED -> stringResource(R.string.audit_day_closed)
    AuditAction.SETTINGS_CHANGED -> stringResource(R.string.audit_settings_changed)
    AuditAction.PIN_CHANGED -> stringResource(R.string.audit_pin_changed)
    AuditAction.BACKUP_EXPORTED -> stringResource(R.string.audit_backup_exported)
    AuditAction.BACKUP_RESTORED -> stringResource(R.string.audit_backup_restored)
    AuditAction.CUSTOMER_ADDED -> stringResource(R.string.audit_customer_added)
    AuditAction.CUSTOMER_EDITED -> stringResource(R.string.audit_customer_edited)
    AuditAction.CUSTOMER_ARCHIVED -> stringResource(R.string.audit_customer_archived)
    AuditAction.SUPPLIER_ADDED -> stringResource(R.string.audit_supplier_added)
    AuditAction.SUPPLIER_EDITED -> stringResource(R.string.audit_supplier_edited)
    AuditAction.SUPPLIER_ARCHIVED -> stringResource(R.string.audit_supplier_archived)
    AuditAction.SUPPLIER_DELETED -> stringResource(R.string.audit_supplier_deleted)
    AuditAction.SUPPLIER_PURCHASE_RECORDED -> stringResource(R.string.audit_supplier_purchase_recorded)
    AuditAction.SUPPLIER_PAYMENT_RECORDED -> stringResource(R.string.audit_supplier_payment_recorded)
    AuditAction.STAFF_CREATED -> stringResource(R.string.audit_staff_created)
    AuditAction.STAFF_UPDATED -> stringResource(R.string.audit_staff_updated)
    AuditAction.STAFF_DEACTIVATED -> stringResource(R.string.audit_staff_deactivated)
    AuditAction.STAFF_REACTIVATED -> stringResource(R.string.audit_staff_reactivated)
    AuditAction.STAFF_CREDENTIAL_RESET -> stringResource(R.string.audit_staff_credential_reset)
    AuditAction.STAFF_SIGNED_IN -> stringResource(R.string.audit_staff_signed_in)
    AuditAction.STAFF_SIGNED_OUT -> stringResource(R.string.audit_staff_signed_out)
    AuditAction.STAFF_MODE_ACTIVATED -> stringResource(R.string.audit_staff_mode_activated)
    AuditAction.OWNER_RECOVERED -> stringResource(R.string.audit_owner_recovered)
    AuditAction.STAFF_PERMISSION_CHANGED -> stringResource(R.string.audit_staff_permission_changed)
    AuditAction.ROLE_PERMISSION_CHANGED -> stringResource(R.string.audit_role_permission_changed)
    AuditAction.SYNC_PAIRED -> stringResource(R.string.audit_sync_paired)
    AuditAction.SYNC_COMPLETED -> stringResource(R.string.audit_sync_completed)
    AuditAction.SYNC_UNPAIRED -> stringResource(R.string.audit_sync_unpaired)
    else -> this
}

@Composable
fun PaymentMethod.label(): String = when (this) {

    PaymentMethod.CASH -> stringResource(R.string.pay_cash)
    PaymentMethod.WALLET -> stringResource(R.string.pay_wallet)
    PaymentMethod.CARD -> stringResource(R.string.pay_card)
    PaymentMethod.BANK_TRANSFER -> stringResource(R.string.pay_bank)
    PaymentMethod.OTHER -> stringResource(R.string.pay_other)
}
