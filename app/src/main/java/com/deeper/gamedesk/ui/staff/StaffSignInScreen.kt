package com.deeper.gamedesk.ui.staff

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GameDeskLockup
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * The staff-mode gate: shown whenever no employee is signed in (cold start,
 * logout, deactivation). Sign-in is phone + passcode; the shared PIN never
 * opens ordinary screens here — it only leads to owner recovery.
 */
@Composable
fun StaffSignInScreen(
    viewModel: StaffAuthViewModel = appViewModel { StaffAuthViewModel(it) },
) {
    var recovering by rememberSaveable { mutableStateOf(false) }
    if (recovering) {
        OwnerRecoveryScreen(viewModel = viewModel, onBack = { recovering = false })
    } else {
        SignInForm(viewModel = viewModel, onRecover = { recovering = true })
    }
}

@Composable
private fun SignInForm(viewModel: StaffAuthViewModel, onRecover: () -> Unit) {
    var phone by rememberSaveable { mutableStateOf("") }
    var passcode by rememberSaveable { mutableStateOf("") }
    var errorRes by rememberSaveable { mutableStateOf<Int?>(null) }

    GatePage {
        GameDeskLockup(modifier = Modifier.padding(bottom = Spacing.xl))
        Text(
            text = stringResource(R.string.staff_sign_in_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = stringResource(R.string.staff_sign_in_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Spacing.sm, bottom = Spacing.lg),
        )
        PhoneField(value = phone, onChange = { phone = it; errorRes = null })
        PasscodeField(
            value = passcode,
            onChange = { passcode = it; errorRes = null },
            label = R.string.label_passcode,
            modifier = Modifier.padding(top = Spacing.md),
        )
        errorRes?.let { res ->
            Text(
                text = stringResource(res),
                style = MaterialTheme.typography.bodyMedium,
                color = GameDeskTokens.colors.danger,
                modifier = Modifier.padding(top = Spacing.md),
            )
        }
        GDButton(
            text = stringResource(R.string.staff_sign_in_action),
            onClick = {
                viewModel.signIn(phone, passcode) { error ->
                    errorRes = error
                    if (error == null) passcode = ""
                }
            },
            enabled = phone.isNotBlank() && passcode.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Spacing.lg),
        )
        TextButton(onClick = onRecover, modifier = Modifier.padding(top = Spacing.md)) {
            Text(stringResource(R.string.staff_recovery_title))
        }
    }
}

/**
 * Owner recovery: the original shared PIN resets an active owner's passcode.
 * The phone identifies which owner when several exist. On success the owner
 * signs in normally with the new passcode.
 */
@Composable
private fun OwnerRecoveryScreen(viewModel: StaffAuthViewModel, onBack: () -> Unit) {
    var phone by rememberSaveable { mutableStateOf("") }
    var pin by rememberSaveable { mutableStateOf("") }
    var passcode by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    var errorRes by rememberSaveable { mutableStateOf<Int?>(null) }

    GatePage {
        Text(
            text = stringResource(R.string.staff_recovery_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = stringResource(R.string.staff_recovery_message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Spacing.sm, bottom = Spacing.lg),
        )
        PhoneField(value = phone, onChange = { phone = it; errorRes = null })
        PasscodeField(
            value = pin,
            onChange = { pin = it; errorRes = null },
            label = R.string.label_master_pin,
            modifier = Modifier.padding(top = Spacing.md),
        )
        PasscodeField(
            value = passcode,
            onChange = { passcode = it; errorRes = null },
            label = R.string.label_passcode_new,
            modifier = Modifier.padding(top = Spacing.md),
        )
        PasscodeField(
            value = confirm,
            onChange = { confirm = it; errorRes = null },
            label = R.string.label_passcode_confirm,
            modifier = Modifier.padding(top = Spacing.md),
        )
        errorRes?.let { res ->
            Text(
                text = stringResource(res),
                style = MaterialTheme.typography.bodyMedium,
                color = GameDeskTokens.colors.danger,
                modifier = Modifier.padding(top = Spacing.md),
            )
        }
        GDButton(
            text = stringResource(R.string.staff_recovery_action),
            onClick = {
                viewModel.recoverOwner(phone, pin, passcode, confirm) { error ->
                    errorRes = error
                    if (error == null) {
                        pin = ""
                        passcode = ""
                        confirm = ""
                        onBack()
                    }
                }
            },
            enabled = phone.isNotBlank() && pin.isNotBlank() &&
                passcode.isNotBlank() && confirm.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Spacing.lg),
        )
        GDButton(
            text = stringResource(R.string.action_cancel),
            onClick = onBack,
            style = GDButtonStyle.SECONDARY,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Spacing.md),
        )
    }
}

/** A gate screen: its content centred, scrollable on short phones and never stretched on tablets. */
@Composable
internal fun GatePage(content: @Composable ColumnScope.() -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .padding(Spacing.xl),
            content = content,
        )
    }
}
