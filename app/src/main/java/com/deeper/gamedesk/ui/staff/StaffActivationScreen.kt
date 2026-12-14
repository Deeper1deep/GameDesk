package com.deeper.gamedesk.ui.staff

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import com.deeper.gamedesk.ui.common.BackHeader
import com.deeper.gamedesk.ui.theme.Sizes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * One-time switch from the shared PIN to individual staff accounts, reached
 * from Settings while legacy-unlocked. Creates (or adopts) the first OWNER
 * account and flips the mode; afterwards everyone signs in with their own
 * account. [pinSet] hides the current-PIN field when no PIN exists yet —
 * recovery then stays unavailable until the owner sets one in Settings.
 */
@Composable
fun StaffActivationScreen(
    pinSet: Boolean,
    onDone: () -> Unit,
    viewModel: StaffAuthViewModel = appViewModel { StaffAuthViewModel(it) },
) {
    var currentPin by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var phone by rememberSaveable { mutableStateOf("") }
    var passcode by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    var errorRes by rememberSaveable { mutableStateOf<Int?>(null) }

    Column(
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .wrapContentWidth()
            .widthIn(max = Sizes.maxContentWidth)
            .padding(Spacing.lg),
    ) {
        BackHeader(title = stringResource(R.string.staff_activate_title), onBack = onDone)
        Text(
            text = stringResource(R.string.staff_activate_explanation),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (pinSet) {
            PasscodeField(
                value = currentPin,
                onChange = { currentPin = it; errorRes = null },
                label = R.string.label_current_pin,
            )
        }
        OutlinedTextField(
            value = name,
            onValueChange = { name = it; errorRes = null },
            label = { Text(stringResource(R.string.label_owner_name)) },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        )
        PhoneField(value = phone, onChange = { phone = it; errorRes = null })
        PasscodeField(
            value = passcode,
            onChange = { passcode = it; errorRes = null },
            label = R.string.label_passcode_new,
        )
        PasscodeField(
            value = confirm,
            onChange = { confirm = it; errorRes = null },
            label = R.string.label_passcode_confirm,
        )
        Text(
            text = stringResource(R.string.staff_activate_warning),
            style = MaterialTheme.typography.bodyMedium,
            color = GameDeskTokens.colors.danger,
        )
        errorRes?.let { res ->
            Text(
                text = stringResource(res),
                style = MaterialTheme.typography.bodyMedium,
                color = GameDeskTokens.colors.danger,
            )
        }
        GDButton(
            text = stringResource(R.string.staff_activate_title),
            onClick = {
                viewModel.activate(
                    currentPin = if (pinSet) currentPin else null,
                    name = name,
                    phone = phone,
                    passcode = passcode,
                    confirm = confirm,
                ) { error ->
                    errorRes = error
                    if (error == null) onDone()
                }
            },
            enabled = name.isNotBlank() && phone.isNotBlank() &&
                passcode.isNotBlank() && confirm.isNotBlank() &&
                (!pinSet || currentPin.isNotBlank()),
            modifier = Modifier.fillMaxWidth(),
        )
        GDButton(
            text = stringResource(R.string.action_cancel),
            onClick = onDone,
            style = GDButtonStyle.SECONDARY,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
