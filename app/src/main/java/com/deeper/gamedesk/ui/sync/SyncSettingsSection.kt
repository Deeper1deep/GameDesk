package com.deeper.gamedesk.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import com.deeper.gamedesk.ui.common.AppConfirmDialog
import com.deeper.gamedesk.ui.common.AppSheet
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
        AppConfirmDialog(
            title = stringResource(R.string.sync_enable),
            message = stringResource(
                if (role == DeviceRole.PRIMARY) {
                    R.string.sync_enable_primary_confirm
                } else {
                    R.string.sync_enable_mirror_confirm
                },
            ),
            confirmLabel = stringResource(R.string.sync_confirm),
            dismissLabel = stringResource(R.string.sync_cancel),
            onConfirm = {
                viewModel.configure(role, label)
                confirmRole = null
            },
            onDismiss = { confirmRole = null },
        )
    }

    if (confirmDisable) {
        val disable = stringResource(R.string.sync_disable_confirm)
        val mirrorNote = stringResource(R.string.sync_disable_mirror_note)
        AppConfirmDialog(
            title = stringResource(R.string.sync_disable),
            message = if (config?.authorityRole == DeviceRole.MIRROR.name) "$disable\n\n$mirrorNote" else disable,
            confirmLabel = stringResource(R.string.sync_disable),
            dismissLabel = stringResource(R.string.sync_cancel),
            destructive = true,
            onConfirm = {
                viewModel.setEnabled(false)
                confirmDisable = false
            },
            onDismiss = { confirmDisable = false },
        )
    }

    if (confirmReturnPrimary) {
        AppConfirmDialog(
            title = stringResource(R.string.sync_return_primary),
            message = stringResource(R.string.sync_return_primary_confirm),
            confirmLabel = stringResource(R.string.sync_confirm),
            dismissLabel = stringResource(R.string.sync_cancel),
            onConfirm = {
                viewModel.returnToPrimary()
                confirmReturnPrimary = false
            },
            onDismiss = { confirmReturnPrimary = false },
        )
    }

    unpairTarget?.let { peerId ->
        AppConfirmDialog(
            title = stringResource(R.string.sync_unpair),
            message = stringResource(R.string.sync_unpair_confirm),
            confirmLabel = stringResource(R.string.sync_unpair),
            dismissLabel = stringResource(R.string.sync_cancel),
            destructive = true,
            onConfirm = {
                viewModel.unpair(peerId)
                unpairTarget = null
            },
            onDismiss = { unpairTarget = null },
        )
    }

    // Six-digit authentication string: shown on both devices, confirmed on both.
    if (status.phase == SyncPhase.PAIRING_CONFIRM && status.pairingCode != null) {
        AppSheet(
            title = stringResource(R.string.sync_pair_new),
            onDismiss = { viewModel.cancelPairing() },
            primaryLabel = stringResource(R.string.sync_code_matches),
            onPrimary = { viewModel.confirmPairing(true) },
            secondaryLabel = stringResource(R.string.sync_cancel_pairing),
            swipeToDismiss = false,
        ) {
            Text(stringResource(R.string.sync_pair_instructions))
            Text(
                text = status.pairingCode,
                style = MaterialTheme.typography.displayMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            status.peerLabel?.let { Text(it) }
        }
    }

    if (state.awaitingOverwriteConfirm) {
        AppConfirmDialog(
            title = stringResource(R.string.sync_conflict_title),
            message = stringResource(R.string.sync_conflict_message),
            confirmLabel = stringResource(R.string.sync_conflict_replace),
            dismissLabel = stringResource(R.string.sync_conflict_keep),
            destructive = true,
            onConfirm = { viewModel.confirmOverwrite() },
            onDismiss = { viewModel.cancelOverwrite() },
        )
    }
}
