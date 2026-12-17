package com.deeper.gamedesk.ui.staff

import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.ui.common.ActionViewModel
import com.deeper.gamedesk.ui.common.messageRes

/**
 * Sign-in, owner recovery and staff-mode activation. Results come back through
 * callbacks as a string resource to show inline (null = success), like the PIN
 * lock screen: these are full-screen gates, not snackbar territory. Passcodes
 * pass straight to the repository and are never kept in state.
 */
class StaffAuthViewModel(private val container: AppContainer) : ActionViewModel() {

    fun signIn(phone: String, passcode: String, onResult: (Int?) -> Unit) = guarded {
        when (val outcome = container.authentication.signIn(phone, passcode)) {
            is Outcome.Ok -> onResult(null)
            is Outcome.Fail -> onResult(
                when (outcome.reason) {
                    FailReason.INVALID_CREDENTIALS -> R.string.err_sign_in_invalid
                    FailReason.INACTIVE_ACCOUNT -> R.string.err_sign_in_inactive
                    FailReason.LOCKED_OUT -> R.string.err_sign_in_locked
                    else -> R.string.err_sign_in_failed
                },
            )
        }
    }

    fun recoverOwner(
        phone: String,
        pin: String,
        newPasscode: String,
        confirm: String,
        onResult: (Int?) -> Unit,
    ) = guarded {
        if (newPasscode != confirm) {
            onResult(R.string.err_staff_passcode_mismatch)
            return@guarded
        }
        when (val outcome = container.authentication.recoverOwner(phone, pin, newPasscode)) {
            is Outcome.Ok -> {
                notify(R.string.msg_owner_recovered)
                onResult(null)
            }
            is Outcome.Fail -> onResult(
                when (outcome.reason) {
                    FailReason.WRONG_PIN -> R.string.err_recovery_pin
                    else -> outcome.reason.messageRes()
                },
            )
        }
    }

    fun activate(
        currentPin: String?,
        name: String,
        phone: String,
        passcode: String,
        confirm: String,
        onResult: (Int?) -> Unit,
    ) = guarded {
        if (name.isBlank()) {
            onResult(R.string.err_staff_name_required)
            return@guarded
        }
        if (passcode != confirm) {
            onResult(R.string.err_staff_passcode_mismatch)
            return@guarded
        }
        when (val outcome = container.authentication.activate(currentPin, name, phone, passcode)) {
            is Outcome.Ok -> {
                notify(R.string.msg_staff_mode_activated)
                onResult(null)
            }
            is Outcome.Fail -> onResult(outcome.reason.messageRes())
        }
    }
}
