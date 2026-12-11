package com.deeper.gamedesk.ui.staff

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.db.Staff
import com.deeper.gamedesk.data.db.StaffRole
import com.deeper.gamedesk.data.repo.StaffDraft
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.StatusPill
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * Employee management (MANAGE_STAFF): list with role and active state, add,
 * edit, passcode reset, deactivate/reactivate. Accounts are never deleted —
 * deactivation preserves history and audit attribution.
 */
@Composable
fun StaffManageScreen(
    onBack: () -> Unit,
    viewModel: StaffManageViewModel = appViewModel { StaffManageViewModel(it) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }

    var editing by remember { mutableStateOf<Staff?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var resetting by remember { mutableStateOf<Staff?>(null) }
    var deactivating by remember { mutableStateOf<Staff?>(null) }
    // Permission sub-screens (MANAGE_STAFF): per-employee overrides and role defaults.
    var permissionsFor by remember { mutableStateOf<Staff?>(null) }
    var editingRoles by rememberSaveable { mutableStateOf(false) }
    val canManageStaff = state.auth.can(AppPermission.MANAGE_STAFF)
    if (canManageStaff) {
        permissionsFor?.let { member ->
            StaffPermissionsScreen(
                member = member,
                onBack = { permissionsFor = null },
                viewModel = viewModel,
            )
            return
        }
        if (editingRoles) {
            RolePermissionsScreen(
                onBack = { editingRoles = false },
                viewModel = viewModel,
            )
            return
        }
    }

    val roleName = { roleId: Long -> state.roles.firstOrNull { it.id == roleId }?.name ?: "" }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            modifier = Modifier
                .fillMaxSize()
                .padding(Spacing.lg),
        ) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.staff_manage_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    TextButton(onClick = onBack) {
                        Text(stringResource(R.string.action_back))
                    }
                }
            }
            item { CurrentUserCard(state = state) }
            item {
                GDButton(
                    text = stringResource(R.string.staff_add),
                    onClick = { adding = true },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (canManageStaff) {
                item {
                    GDButton(
                        text = stringResource(R.string.role_permissions_title),
                        onClick = { editingRoles = true },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (state.loaded && state.staff.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.staff_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(state.staff, key = { it.id }) { member ->
                GDCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = member.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "${member.phone} — ${roleName(member.roleId)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        StatusPill(
                            text = stringResource(
                                if (member.isActive) R.string.label_staff_active
                                else R.string.label_staff_inactive,
                            ),
                            color = if (member.isActive) {
                                GameDeskTokens.colors.success
                            } else {
                                GameDeskTokens.colors.danger
                            },
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        TextButton(onClick = { editing = member }) {
                            Text(stringResource(R.string.staff_edit))
                        }
                        if (canManageStaff) {
                            TextButton(onClick = { permissionsFor = member }) {
                                Text(stringResource(R.string.staff_permissions_title))
                            }
                        }
                        TextButton(onClick = { resetting = member }) {
                            Text(stringResource(R.string.staff_reset_passcode))
                        }
                        if (member.isActive) {
                            TextButton(onClick = { deactivating = member }) {
                                Text(stringResource(R.string.staff_deactivate))
                            }
                        } else {
                            TextButton(onClick = { viewModel.reactivate(member.id) }) {
                                Text(stringResource(R.string.staff_reactivate))
                            }
                        }
                    }
                }
            }
        }
        SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
    }

    if (adding) {
        StaffFormDialog(
            titleRes = R.string.staff_add,
            initial = null,
            roles = state.roles,
            onDismiss = { adding = false },
            onSave = { draft, passcode, confirm ->
                viewModel.create(draft, passcode, confirm) { adding = false }
            },
        )
    }
    editing?.let { member ->
        StaffFormDialog(
            titleRes = R.string.staff_edit,
            initial = member,
            roles = state.roles,
            onDismiss = { editing = null },
            onSave = { draft, _, _ ->
                viewModel.update(member.id, draft) { editing = null }
            },
        )
    }
    resetting?.let { member ->
        ResetPasscodeDialog(
            onDismiss = { resetting = null },
            onConfirm = { passcode, confirm ->
                viewModel.resetPasscode(member.id, passcode, confirm) { resetting = null }
            },
        )
    }
    deactivating?.let { member ->
        AlertDialog(
            onDismissRequest = { deactivating = null },
            title = { Text(stringResource(R.string.staff_deactivate_title)) },
            text = { Text(stringResource(R.string.staff_deactivate_message)) },
            confirmButton = {
                TextButton(onClick = {
                    deactivating = null
                    viewModel.deactivate(member.id)
                }) { Text(stringResource(R.string.staff_deactivate)) }
            },
            dismissButton = {
                TextButton(onClick = { deactivating = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

/** Who is signed in right now, shared by Settings and staff management. */
@Composable
fun CurrentUserCard(state: StaffManageUiState) {
    GDCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.staff_current_user),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        val auth = state.auth
        if (auth.isSignedIn) {
            Text(
                text = auth.staffName.orEmpty(),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "${stringResource(R.string.label_role)}: ${auth.roleName.orEmpty()}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            auth.signedInAtWall?.let { at ->
                Text(
                    text = stringResource(R.string.staff_signed_in_at, Formatting.dateTime(at)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(R.string.staff_status_connected),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = stringResource(R.string.staff_no_user),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StaffFormDialog(
    titleRes: Int,
    initial: Staff?,
    roles: List<StaffRole>,
    onDismiss: () -> Unit,
    onSave: (StaffDraft, String, String) -> Unit,
) {
    var name by rememberSaveable(initial?.id) { mutableStateOf(initial?.name ?: "") }
    var phone by rememberSaveable(initial?.id) { mutableStateOf(initial?.phone ?: "") }
    var roleId by rememberSaveable(initial?.id) {
        mutableStateOf(initial?.roleId ?: roles.lastOrNull()?.id ?: 0L)
    }
    var passcode by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    val creating = initial == null
    val ready = name.isNotBlank() && phone.isNotBlank() && roleId != 0L &&
        (!creating || (passcode.isNotBlank() && confirm.isNotBlank()))

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(titleRes)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.label_staff_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                PhoneField(value = phone, onChange = { phone = it })
                Text(
                    text = stringResource(R.string.label_role),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val selectedRole = roles.firstOrNull { it.id == roleId } ?: roles.firstOrNull()
                if (selectedRole != null) {
                    ChoiceRow(
                        options = roles,
                        selected = selectedRole,
                        label = { it.name },
                        onSelect = { roleId = it.id },
                    )
                }
                if (creating) {
                    PasscodeField(
                        value = passcode,
                        onChange = { passcode = it },
                        label = R.string.label_passcode,
                    )
                    PasscodeField(
                        value = confirm,
                        onChange = { confirm = it },
                        label = R.string.label_passcode_confirm,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = ready,
                onClick = { onSave(StaffDraft(name.trim(), phone.trim(), roleId), passcode, confirm) },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun ResetPasscodeDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit,
) {
    var passcode by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.staff_reset_passcode)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                Text(
                    text = stringResource(R.string.staff_reset_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PasscodeField(
                    value = passcode,
                    onChange = { passcode = it },
                    label = R.string.label_passcode_new,
                )
                PasscodeField(
                    value = confirm,
                    onChange = { confirm = it },
                    label = R.string.label_passcode_confirm,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = passcode.isNotBlank() && confirm.isNotBlank(),
                onClick = { onConfirm(passcode, confirm) },
            ) { Text(stringResource(R.string.action_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
