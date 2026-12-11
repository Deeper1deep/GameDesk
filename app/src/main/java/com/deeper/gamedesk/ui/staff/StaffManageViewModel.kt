package com.deeper.gamedesk.ui.staff

import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthState
import com.deeper.gamedesk.data.db.RolePermission
import com.deeper.gamedesk.data.db.Staff
import com.deeper.gamedesk.data.db.StaffPermissionOverride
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
    val rolePermissions: List<RolePermission> = emptyList(),
    val overrides: List<StaffPermissionOverride> = emptyList(),
    val auth: AuthState = AuthState(),
    val loaded: Boolean = false,
) {
    /** Role default for one cell; a missing row means denied. */
    fun roleGrant(roleId: Long, permission: AppPermission): Boolean =
        rolePermissions.firstOrNull { it.roleId == roleId && it.permissionId == permission.name }
            ?.isGranted ?: false

    /** The employee's override for one permission, or null when the role decides. */
    fun override(staffId: Long, permission: AppPermission): Boolean? =
        overrides.firstOrNull { it.staffId == staffId && it.permissionId == permission.name }
            ?.isGranted

    /** Effective grant, same resolution as the repository gate: override, else role, else denied. */
    fun effective(member: Staff, permission: AppPermission): Boolean =
        override(member.id, permission) ?: roleGrant(member.roleId, permission)
}

/**
 * Employee list and account actions. Every write goes through StaffRepository,
 * which enforces MANAGE_STAFF; this screen is only reachable with that
 * permission, but the repository check is the real gate.
 */
class StaffManageViewModel(private val container: AppContainer) : ActionViewModel() {

    val state: StateFlow<StaffManageUiState> = combine(
        container.staff.observeAll(),
        container.staff.observeRoles(),
        container.staff.observeRolePermissions(),
        container.staff.observeOverrides(),
        container.auth.state,
    ) { staff, roles, rolePermissions, overrides, auth ->
        StaffManageUiState(
            staff = staff,
            roles = roles,
            rolePermissions = rolePermissions,
            overrides = overrides,
            auth = auth,
            loaded = true,
        )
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

    // Permission writes go through StaffRepository, which re-checks
    // MANAGE_STAFF and the last-owner guard; the observed rows above refresh
    // these screens and the provider snapshot as soon as a write lands.

    fun setRolePermission(roleId: Long, permission: AppPermission, granted: Boolean) = guarded {
        when (val outcome = container.staff.setRolePermission(roleId, permission, granted)) {
            is Outcome.Ok -> notify(R.string.msg_permissions_updated)
            is Outcome.Fail -> handle(outcome)
        }
    }

    fun setStaffOverride(staffId: Long, permission: AppPermission, granted: Boolean) = guarded {
        when (val outcome = container.staff.setStaffOverride(staffId, permission, granted)) {
            is Outcome.Ok -> notify(R.string.msg_permissions_updated)
            is Outcome.Fail -> handle(outcome)
        }
    }

    fun clearStaffOverride(staffId: Long, permission: AppPermission) = guarded {
        when (val outcome = container.staff.clearStaffOverride(staffId, permission)) {
            is Outcome.Ok -> notify(R.string.msg_permissions_updated)
            is Outcome.Fail -> handle(outcome)
        }
    }

    fun clearStaffOverrides(staffId: Long) = guarded {
        when (val outcome = container.staff.clearStaffOverrides(staffId)) {
            is Outcome.Ok -> notify(R.string.msg_permissions_updated)
            is Outcome.Fail -> handle(outcome)
        }
    }
}
