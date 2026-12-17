package com.deeper.gamedesk.ui.common

import androidx.annotation.StringRes
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.repo.FailReason

/** A one-off message for a snackbar. */
data class UiMessage(@StringRes val resId: Int)

@StringRes
fun FailReason.messageRes(): Int = when (this) {
    FailReason.INVALID_INPUT -> R.string.err_invalid_input
    FailReason.DUPLICATE_NUMBER -> R.string.err_duplicate_number
    FailReason.DUPLICATE_NAME -> R.string.err_duplicate_name
    FailReason.STATION_UNAVAILABLE -> R.string.err_station_unavailable
    FailReason.STATION_BUSY -> R.string.err_station_busy
    FailReason.NOT_FOUND -> R.string.err_not_found
    FailReason.INVALID_STATE -> R.string.err_invalid_state
    FailReason.OVERPAYMENT -> R.string.err_overpayment
    FailReason.INSUFFICIENT_STOCK -> R.string.err_insufficient_stock
    FailReason.ALREADY_CLOSED -> R.string.err_already_closed
    FailReason.INVALID_BACKUP -> R.string.err_invalid_backup
    FailReason.WRONG_PIN -> R.string.err_wrong_pin
    FailReason.UNAUTHORIZED -> R.string.err_unauthorized
    FailReason.DUPLICATE_PHONE -> R.string.err_staff_phone_used
    FailReason.INVALID_PHONE -> R.string.err_staff_phone_invalid
    FailReason.INVALID_PASSCODE -> R.string.err_staff_passcode_short
    FailReason.INVALID_CREDENTIALS -> R.string.err_sign_in_invalid
    FailReason.INACTIVE_ACCOUNT -> R.string.err_sign_in_inactive
    FailReason.LOCKED_OUT -> R.string.err_sign_in_locked
    FailReason.LAST_OWNER -> R.string.err_staff_last_owner
    FailReason.LAST_OWNER_MANAGE_STAFF -> R.string.err_staff_last_owner_permission
    FailReason.BACKUP_PASSWORD_REQUIRED -> R.string.err_backup_password_required
    FailReason.BACKUP_WRONG_PASSWORD -> R.string.err_backup_wrong_password
    FailReason.BACKUP_CORRUPT -> R.string.err_backup_corrupt
    FailReason.BACKUP_UNSUPPORTED -> R.string.err_backup_unsupported
    FailReason.BACKUP_EXPORT_FAILED -> R.string.err_backup_export_failed
    FailReason.BACKUP_IMPORT_FAILED -> R.string.err_backup_import_failed
    FailReason.BACKUP_PASSWORD_EMPTY -> R.string.backup_password_empty
    FailReason.MIRROR_READ_ONLY -> R.string.err_mirror_read_only
}
