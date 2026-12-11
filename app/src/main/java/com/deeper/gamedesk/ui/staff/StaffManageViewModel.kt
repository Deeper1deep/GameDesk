package com.deeper.gamedesk.ui.staff

import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.auth.AuthState
import com.deeper.gamedesk.data.db.Staff
import com.deeper.gamedesk.data.db.StaffRole
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.StaffDraft
import com.deeper.gamedesk.ui.common.ActionViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class StaffManageUiState(
    val staff: List<Staff> = emptyList(),
    val roles: List<StaffRole> = emptyList(),
    val auth: AuthState = AuthState(),
    val loaded: Boolean = false,
)

/**
 * Employee list and account actions. Every write goes through StaffRepository,
 * which enforces MANAGE_STAFF; this screen is only reachable with that
 * permission, but the repository check is the real gate.
 */
class StaffManageViewModel(private val container: AppContainer) : ActionViewModel() {

    val state: StateFlow<StaffManageUiState> = combine(
        container.staff.observeAll(),
        container.staff.observeRoles(),
        container.auth.state,
    ) { staff, roles, auth ->
        StaffManageUiState(staff = staff, roles = roles, auth = auth, loaded = true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StaffManageUiState())

    fun create(draft: StaffDraft, passcode: String, confirm: String, onDone: () -> Unit) = guarded {
        if (draft.name.isBlank()) {
            notify(R.string.err_staff_name_required)
            return@guarded
        }
        if (passcode != confirm) {
            notify(R.string.err_staff_passcode_mismatch)
            return@guarded
        }
        when (val outcome = container.staff.create(draft, passcode)) {
            is Outcome.Ok -> {
                notify(R.string.msg_staff_saved)
                onDone()
            }
            is Outcome.Fail -> if (outcome.reason == FailReason.INVALID_INPUT) {
                notify(R.string.err_staff_save_failed)
            } else {
                handle(outcome)
            }
        }
    }

    fun update(id: Long, draft: StaffDraft, onDone: () -> Unit) = guarded {
        if (draft.name.isBlank()) {
            notify(R.string.err_staff_name_required)
            return@guarded
        }
        when (val outcome = container.staff.update(id, draft)) {
            is Outcome.Ok -> {
                notify(R.string.msg_staff_saved)
                onDone()
            }
            is Outcome.Fail -> if (outcome.reason == FailReason.INVALID_INPUT) {
                notify(R.string.err_staff_save_failed)
            } else {
                handle(outcome)
            }
        }
    }

    fun resetPasscode(id: Long, passcode: String, confirm: String, onDone: () -> Unit) = guarded {
        if (passcode != confirm) {
            notify(R.string.err_staff_passcode_mismatch)
            return@guarded
        }
        when (val outcome = container.staff.resetPasscode(id, passcode)) {
            is Outcome.Ok -> {
                notify(R.string.msg_passcode_updated)
                onDone()
            }
            is Outcome.Fail -> handle(outcome)
        }
    }

    fun deactivate(id: Long) = guarded {
        handle(container.staff.deactivate(id))
    }

    fun reactivate(id: Long) = guarded {
        handle(container.staff.reactivate(id))
    }
}
