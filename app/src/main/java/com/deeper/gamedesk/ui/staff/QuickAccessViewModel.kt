package com.deeper.gamedesk.ui.staff

import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.auth.LockTimeout
import com.deeper.gamedesk.data.auth.QuickAccessUi
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.ui.common.ActionViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Quick-PIN unlock, switch user, and the quick-access settings. Secrets pass straight through. */
class QuickAccessViewModel(private val container: AppContainer) : ActionViewModel() {
    private val quick = container.quickAccess

    val ui: StateFlow<QuickAccessUi> = quick.ui

    private val _lockoutMillis = MutableStateFlow(0L)
    val lockoutMillis: StateFlow<Long> = _lockoutMillis.asStateFlow()

    private val _timeout = MutableStateFlow(quick.timeout)
    val timeout: StateFlow<LockTimeout> = _timeout.asStateFlow()

    private val _hasPin = MutableStateFlow(false)
    val hasPin: StateFlow<Boolean> = _hasPin.asStateFlow()

    fun refresh() {
        _lockoutMillis.value = quick.unlockLockoutRemainingMillis()
        _timeout.value = quick.timeout
        viewModelScope.launch {
            _hasPin.value = container.auth.state.value.staffId
                ?.let { container.staff.get(it) }
                ?.let(quick::hasQuickPin) ?: false
        }
    }

    /** [onResult] gets null on success, otherwise the message to show inline. */
    fun unlock(pin: String, onResult: (Int?) -> Unit) = guarded {
        val outcome = quick.unlockWithPin(pin)
        refresh()
        onResult(
            when ((outcome as? Outcome.Fail)?.reason) {
                null -> null
                FailReason.LOCKED_OUT -> R.string.err_quick_pin_locked
                FailReason.INVALID_CREDENTIALS -> R.string.err_quick_pin_wrong
                else -> R.string.err_quick_pin_unavailable
            },
        )
    }

    fun switchUser() = guarded { quick.switchUser() }

    fun lockNow() = guarded { quick.lock("manual") }

    fun setPin(passcode: String, pin: String, confirm: String, onResult: (Int?) -> Unit) = guarded {
        if (pin != confirm) {
            onResult(R.string.err_staff_passcode_mismatch)
            return@guarded
        }
        val outcome = quick.setQuickPin(passcode, pin)
        refresh()
        onResult(failText(outcome))
        if (outcome is Outcome.Ok) notify(R.string.msg_quick_pin_saved)
    }

    fun removePin() = guarded {
        quick.removeQuickPin()
        refresh()
    }

    fun setTimeout(value: LockTimeout, passcode: String, onResult: (Int?) -> Unit) = guarded {
        val outcome = quick.setTimeout(value, passcode)
        refresh()
        onResult(failText(outcome))
    }

    private fun failText(outcome: Outcome<*>): Int? = when ((outcome as? Outcome.Fail)?.reason) {
        null -> null
        FailReason.INVALID_CREDENTIALS -> R.string.err_sign_in_invalid
        FailReason.LOCKED_OUT -> R.string.err_sign_in_locked
        FailReason.INVALID_PASSCODE -> R.string.err_quick_pin_format
        FailReason.UNAUTHORIZED -> R.string.err_quick_owner_only
        else -> R.string.err_quick_pin_unavailable
    }

    /** Lifecycle and idle hooks, called by MainActivity. */
    fun onBackgrounded() { viewModelScope.launch { quick.onBackgrounded() } }

    fun onForegrounded() { viewModelScope.launch { quick.onForegrounded() } }

    fun tick() { viewModelScope.launch { quick.tick() } }

    fun touch() = quick.touch()
}
