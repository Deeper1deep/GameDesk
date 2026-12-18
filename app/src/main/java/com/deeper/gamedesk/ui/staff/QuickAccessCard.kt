package com.deeper.gamedesk.ui.staff

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.auth.LockTimeout
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

private enum class QuickDialog { PIN, TIMEOUT }

/** Settings card for staff mode: quick PIN, lock now, switch user and (owner) the lock timeout. */
@Composable
fun QuickAccessCard(
    isOwner: Boolean,
    viewModel: QuickAccessViewModel = appViewModel { QuickAccessViewModel(it) },
) {
    val hasPin by viewModel.hasPin.collectAsStateWithLifecycle()
    val timeout by viewModel.timeout.collectAsStateWithLifecycle()
    var dialog by rememberSaveable { mutableStateOf<QuickDialog?>(null) }
    LaunchedEffect(Unit) { viewModel.refresh() }

    GDCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.quick_access_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(if (hasPin) R.string.quick_pin_set else R.string.quick_pin_not_set),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            GDButton(
                text = stringResource(if (hasPin) R.string.quick_pin_change else R.string.quick_pin_create),
                onClick = { dialog = QuickDialog.PIN },
                style = GDButtonStyle.SECONDARY,
                modifier = Modifier.fillMaxWidth(),
            )
            if (hasPin) {
                GDButton(
                    text = stringResource(R.string.quick_pin_remove),
                    onClick = viewModel::removePin,
                    style = GDButtonStyle.SECONDARY,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (isOwner) {
                GDButton(
                    text = stringResource(R.string.quick_timeout_button, timeoutLabel(timeout)),
                    onClick = { dialog = QuickDialog.TIMEOUT },
                    style = GDButtonStyle.SECONDARY,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            GDButton(
                text = stringResource(R.string.quick_lock_now),
                onClick = viewModel::lockNow,
                style = GDButtonStyle.SECONDARY,
                modifier = Modifier.fillMaxWidth(),
            )
            GDButton(
                text = stringResource(R.string.quick_switch_user),
                onClick = viewModel::switchUser,
                style = GDButtonStyle.SECONDARY,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    when (dialog) {
        QuickDialog.PIN -> SetPinDialog(viewModel, onDone = { dialog = null })
        QuickDialog.TIMEOUT -> TimeoutDialog(viewModel, current = timeout, onDone = { dialog = null })
        null -> Unit
    }
}

@Composable
private fun timeoutLabel(timeout: LockTimeout): String = when (timeout) {
    LockTimeout.IMMEDIATELY -> stringResource(R.string.quick_timeout_immediately)
    else -> stringResource(R.string.quick_timeout_minutes, timeout.minutes)
}

@Composable
private fun SetPinDialog(viewModel: QuickAccessViewModel, onDone: () -> Unit) {
    var passcode by rememberSaveable { mutableStateOf("") }
    var pin by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    var errorRes by rememberSaveable { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.quick_pin_create)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.quick_pin_explain), style = MaterialTheme.typography.bodyMedium)
                PasscodeField(passcode, { passcode = it; errorRes = null }, R.string.quick_current_passcode)
                PasscodeField(pin, { pin = it; errorRes = null }, R.string.quick_new_pin)
                PasscodeField(confirm, { confirm = it; errorRes = null }, R.string.quick_confirm_pin)
                errorRes?.let {
                    Text(stringResource(it), color = GameDeskTokens.colors.danger, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = passcode.isNotBlank() && pin.length >= 4 && confirm.isNotBlank(),
                onClick = {
                    viewModel.setPin(passcode, pin, confirm) { error ->
                        errorRes = error
                        if (error == null) onDone()
                    }
                },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun TimeoutDialog(viewModel: QuickAccessViewModel, current: LockTimeout, onDone: () -> Unit) {
    var choice by rememberSaveable { mutableStateOf(current.minutes) }
    var passcode by rememberSaveable { mutableStateOf("") }
    var errorRes by rememberSaveable { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.quick_timeout_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                LockTimeout.entries.forEach { option ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = choice == option.minutes, onClick = { choice = option.minutes }),
                    ) {
                        RadioButton(selected = choice == option.minutes, onClick = null)
                        Text(timeoutLabel(option), modifier = Modifier.padding(start = Spacing.sm))
                    }
                }
                PasscodeField(passcode, { passcode = it; errorRes = null }, R.string.quick_current_passcode)
                errorRes?.let {
                    Text(stringResource(it), color = GameDeskTokens.colors.danger, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = passcode.isNotBlank(),
                onClick = {
                    viewModel.setTimeout(LockTimeout.fromMinutes(choice), passcode) { error ->
                        errorRes = error
                        if (error == null) onDone()
                    }
                },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.action_cancel)) } },
    )
}
