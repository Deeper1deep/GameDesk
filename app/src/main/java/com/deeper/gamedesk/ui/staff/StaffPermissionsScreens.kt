package com.deeper.gamedesk.ui.staff

import com.deeper.gamedesk.ui.theme.GameDeskTokens
import androidx.compose.material3.HorizontalDivider
import com.deeper.gamedesk.ui.common.BackHeader
import com.deeper.gamedesk.ui.common.PageColumn
import com.deeper.gamedesk.ui.common.SwitchRow
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.BuiltInRoles
import com.deeper.gamedesk.data.db.Staff
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDCard

/** Arabic label for each permission in the catalogue. */
@StringRes
fun AppPermission.labelRes(): Int = when (this) {
    AppPermission.APPLY_DISCOUNT -> R.string.perm_apply_discount
    AppPermission.VOID_SALE -> R.string.perm_void_sale
    AppPermission.RECORD_EXPENSE -> R.string.perm_record_expense
    AppPermission.VIEW_REPORTS -> R.string.perm_view_reports
    AppPermission.DAY_CLOSING -> R.string.perm_day_closing
    AppPermission.BACKUP_EXPORT -> R.string.perm_backup_export
    AppPermission.BACKUP_IMPORT -> R.string.perm_backup_import
    AppPermission.MANAGE_STAFF -> R.string.perm_manage_staff
    AppPermission.MANAGE_PRODUCTS -> R.string.perm_manage_products
    AppPermission.MANAGE_STATIONS -> R.string.perm_manage_stations
    AppPermission.MANAGE_STATION_PRICING -> R.string.perm_manage_station_pricing
    AppPermission.MANAGE_SUPPLIERS -> R.string.perm_manage_suppliers
    AppPermission.SUPPLIER_TRANSACTIONS -> R.string.perm_supplier_transactions
}

/**
 * صلاحيات الموظف: per-employee permission toggles. Each row shows the
 * effective state and where it comes from — a personal override or the role
 * default — so the owner can see why a permission is on or off. Toggling
 * writes an override; clearing it (one row, or all via
 * إعادة تعيين إلى صلاحيات الدور) falls back to the role. Writes go through
 * StaffRepository, which enforces MANAGE_STAFF and the last-owner guard.
 */
@Composable
fun StaffPermissionsScreen(
    member: Staff,
    onBack: () -> Unit,
    viewModel: StaffManageViewModel,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }
    // The live row, so role/name edits and override writes reflect at once.
    val current = state.staff.firstOrNull { it.id == member.id } ?: member
    val roleName = state.roles.firstOrNull { it.id == current.roleId }?.name ?: ""

    PageColumn(snackbar = snackbar) {
        item { BackHeader(title = stringResource(R.string.staff_permissions_title), onBack = onBack) }
        item {
            GDCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = current.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${current.phone} — $roleName",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            GDCard(modifier = Modifier.fillMaxWidth()) {
                AppPermission.entries.forEachIndexed { index, permission ->
                    if (index > 0) HorizontalDivider(color = GameDeskTokens.colors.cardBorder)
                    val override = state.override(current.id, permission)
                    SwitchRow(
                        title = stringResource(permission.labelRes()),
                        supporting = stringResource(
                            if (override != null) {
                                R.string.staff_permission_source_override
                            } else {
                                R.string.staff_permission_source_role
                            },
                        ),
                        checked = state.effective(current, permission),
                        onCheckedChange = { granted ->
                            viewModel.setStaffOverride(current.id, permission, granted)
                        },
                    )
                    if (override != null) {
                        TextButton(onClick = { viewModel.clearStaffOverride(current.id, permission) }) {
                            Text(stringResource(R.string.staff_permission_clear))
                        }
                    }
                }
            }
        }
        item {
            GDButton(
                text = stringResource(R.string.staff_permissions_reset),
                onClick = { viewModel.clearStaffOverrides(current.id) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * صلاحيات الأدوار: the manager and cashier role defaults. The owner matrix
 * is fixed and not shown as editable, so staff management can never be
 * switched off for every owner through a default. Writes go through
 * StaffRepository (MANAGE_STAFF enforced there) and take effect on the next
 * permission decision.
 */
@Composable
fun RolePermissionsScreen(
    onBack: () -> Unit,
    viewModel: StaffManageViewModel,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }
    val editableRoles = state.roles.filter { it.roleType != BuiltInRoles.OWNER_TYPE }

    PageColumn(snackbar = snackbar) {
        item { BackHeader(title = stringResource(R.string.role_permissions_title), onBack = onBack) }
        item {
            Text(
                text = stringResource(R.string.role_permissions_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(editableRoles, key = { it.id }) { role ->
            GDCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = role.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                AppPermission.entries.forEach { permission ->
                    SwitchRow(
                        title = stringResource(permission.labelRes()),
                        checked = state.roleGrant(role.id, permission),
                        onCheckedChange = { granted ->
                            viewModel.setRolePermission(role.id, permission, granted)
                        },
                    )
                }
            }
        }
    }
}
