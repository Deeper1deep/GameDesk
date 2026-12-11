package com.deeper.gamedesk.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.sync.DeviceRole
import com.deeper.gamedesk.data.sync.SyncPhase
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * Sync controls in Settings. Explains the mirror design honestly in the UI:
 * local Wi-Fi only, primary owns the data, mirror is a read-only copy,
 * sync is not a cloud backup. Every button performs the real operation.
 */
@Composable
fun SyncSettingsSection(viewModel: SyncViewModel = appViewModel { SyncViewModel(it) }) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val config = state.config
    val status = state.status

    var label by remember(config?.deviceId) { mutableStateOf(config?.deviceLabel ?: "") }
    var confirmRole by remember { mutableStateOf<DeviceRole?>(null) }
    var confirmDisable by remember { mutableStateOf(false) }
    var confirmReturnPrimary by remember { mutableStateOf(false) }
    var unpairTarget by remember { mutableStateOf<String?>(null) }

    DisposableEffect(viewModel) {
        onDispose { viewModel.stopDiscovery() }
    }

    GDCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Text(
                text = stringResource(R.string.sync_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.sync_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.sync_local_only),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.sync_not_backup_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (config == null) {
                Text(
                    text = stringResource(R.string.sync_not_configured),
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(stringResource(R.string.sync_device_label)) },
                    placeholder = { Text(stringResource(R.string.sync_device_label_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                GDButton(
                    text = stringResource(R.string.sync_choose_primary),
                    onClick = { confirmRole = DeviceRole.PRIMARY },
                    modifier = Modifier.fillMaxWidth(),
                )
                GDButton(
                    text = stringResource(R.string.sync_choose_mirror),
                    onClick = { confirmRole = DeviceRole.MIRROR },
                    style = GDButtonStyle.SECONDARY,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                val isPrimary = config.authorityRole == DeviceRole.PRIMARY.name
                Text(
                    text = stringResource(
                        if (isPrimary) R.string.sync_role_primary else R.string.sync_role_mirror,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(
                        if (isPrimary) {
                            R.string.sync_primary_description
                        } else {
                            R.string.sync_mirror_description
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!isPrimary) {
                    Text(
                        text = stringResource(R.string.sync_offline_copy),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(stringResource(R.string.sync_device_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (label.isNotBlank() && label != config.deviceLabel) {
                    GDButton(
                        text = stringResource(R.string.sync_save_label),
                        onClick = { viewModel.renameDevice(label) },
                        style = GDButtonStyle.SECONDARY,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(
                    text = stringResource(R.string.sync_last) + ": " +
                        (config.lastSuccessfulSyncAt?.let { Formatting.dateTime(it) }
                            ?: stringResource(R.string.sync_never)),
                    style = MaterialTheme.typography.bodyMedium,
                )

                // Progress / outcome, real states only — no invented percentages.
                val progressRes = when (status.phase) {
                    SyncPhase.DISCOVERING -> R.string.sync_searching
                    SyncPhase.PAIRING_WAITING -> R.string.sync_pair_waiting
                    SyncPhase.CONNECTING -> R.string.sync_connecting
                    SyncPhase.AUTHENTICATING -> R.string.sync_authenticating
                    SyncPhase.DOWNLOADING -> R.string.sync_downloading
                    SyncPhase.APPLYING -> R.string.sync_applying
                    SyncPhase.SUCCESS -> R.string.sync_success
                    else -> null
                }
                if (progressRes != null) {
                    Text(
                        text = stringResource(progressRes),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (status.phase == SyncPhase.ERROR && status.error != null) {
                    Text(
                        text = stringResource(status.error.messageRes()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                if (config.syncEnabled) {
                    if (isPrimary) {
                        Text(
                            text = stringResource(R.string.sync_server_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        GDButton(
                            text = stringResource(R.string.sync_pair_new),
                            onClick = { viewModel.beginPairing() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        GDButton(
                            text = stringResource(
                                if (state.peers.isEmpty()) {
                                    R.string.sync_pair_new
                                } else {
                                    R.string.sync_search_again
                                },
                            ),
                            onClick = { viewModel.startDiscovery() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (status.phase == SyncPhase.DISCOVERING &&
                            status.discovered.isEmpty()
                        ) {
                            Text(
                                text = stringResource(R.string.sync_no_devices),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        status.discovered.forEach { primary ->
                            val paired = state.peers.any { it.peerDeviceId == primary.deviceId }
                            GDButton(
                                text = primary.label + " — " + stringResource(
                                    if (paired) R.string.sync_now else R.string.sync_pair_new,
                                ),
                                onClick = {
                                    if (paired) {
                                        viewModel.syncNow(primary)
                                    } else {
                                        viewModel.pairWith(primary)
                                    }
                                },
                                style = GDButtonStyle.SECONDARY,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    GDButton(
                        text = stringResource(R.string.sync_disable),
                        onClick = { confirmDisable = true },
                        style = GDButtonStyle.DANGER,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    GDButton(
                        text = stringResource(R.string.sync_resume),
                        onClick = { viewModel.setEnabled(true) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Text(
                    text = stringResource(R.string.sync_paired_devices),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (state.peers.isEmpty()) {
                    Text(
                        text = stringResource(R.string.sync_no_paired_devices),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state.peers.forEach { peer ->
                    Text(
                        text = peer.peerLabel,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    GDButton(
                        text = stringResource(R.string.sync_unpair),
                        onClick = { unpairTarget = peer.peerDeviceId },
                        style = GDButtonStyle.DANGER,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (!isPrimary && state.peers.isEmpty()) {
                    GDButton(
                        text = stringResource(R.string.sync_return_primary),
                        onClick = { confirmReturnPrimary = true },
                        style = GDButtonStyle.SECONDARY,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    confirmRole?.let { role ->
        AlertDialog(
            onDismissRequest = { confirmRole = null },
            title = { Text(stringResource(R.string.sync_enable)) },
            text = {
                Text(
                    stringResource(
                        if (role == DeviceRole.PRIMARY) {
                            R.string.sync_enable_primary_confirm
                        } else {
                            R.string.sync_enable_mirror_confirm
                        },
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.configure(role, label)
                    confirmRole = null
                }) { Text(stringResource(R.string.sync_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRole = null }) {
                    Text(stringResource(R.string.sync_cancel))
                }
            },
        )
    }

    if (confirmDisable) {
        AlertDialog(
            onDismissRequest = { confirmDisable = false },
            title = { Text(stringResource(R.string.sync_disable)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text(stringResource(R.string.sync_disable_confirm))
                    if (config?.authorityRole == DeviceRole.MIRROR.name) {
                        Text(stringResource(R.string.sync_disable_mirror_note))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.setEnabled(false)
                    confirmDisable = false
                }) { Text(stringResource(R.string.sync_disable)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisable = false }) {
                    Text(stringResource(R.string.sync_cancel))
                }
            },
        )
    }

    if (confirmReturnPrimary) {
        AlertDialog(
            onDismissRequest = { confirmReturnPrimary = false },
            title = { Text(stringResource(R.string.sync_return_primary)) },
            text = { Text(stringResource(R.string.sync_return_primary_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.returnToPrimary()
                    confirmReturnPrimary = false
                }) { Text(stringResource(R.string.sync_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmReturnPrimary = false }) {
                    Text(stringResource(R.string.sync_cancel))
                }
            },
        )
    }

    unpairTarget?.let { peerId ->
        AlertDialog(
            onDismissRequest = { unpairTarget = null },
            title = { Text(stringResource(R.string.sync_unpair)) },
            text = { Text(stringResource(R.string.sync_unpair_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.unpair(peerId)
                    unpairTarget = null
                }) { Text(stringResource(R.string.sync_unpair)) }
            },
            dismissButton = {
                TextButton(onClick = { unpairTarget = null }) {
                    Text(stringResource(R.string.sync_cancel))
                }
            },
        )
    }

    // Six-digit authentication string: shown on both devices, confirmed on both.
    if (status.phase == SyncPhase.PAIRING_CONFIRM && status.pairingCode != null) {
        AlertDialog(
            onDismissRequest = { viewModel.cancelPairing() },
            title = { Text(stringResource(R.string.sync_pair_new)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Text(stringResource(R.string.sync_pair_instructions))
                    Text(
                        text = status.pairingCode,
                        style = MaterialTheme.typography.displayMedium,
                    )
                    status.peerLabel?.let { Text(it) }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmPairing(true) }) {
                    Text(stringResource(R.string.sync_code_matches))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelPairing() }) {
                    Text(stringResource(R.string.sync_cancel_pairing))
                }
            },
        )
    }

    if (state.awaitingOverwriteConfirm) {
        AlertDialog(
            onDismissRequest = { viewModel.cancelOverwrite() },
            title = { Text(stringResource(R.string.sync_conflict_title)) },
            text = { Text(stringResource(R.string.sync_conflict_message)) },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmOverwrite() }) {
                    Text(stringResource(R.string.sync_conflict_replace))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelOverwrite() }) {
                    Text(stringResource(R.string.sync_conflict_keep))
                }
            },
        )
    }
}
