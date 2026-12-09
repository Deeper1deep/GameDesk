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
}
