package com.deeper.gamedesk.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GameDeskLockup
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing
import kotlinx.coroutines.delay

/**
 * Shown at app start when a PIN is set, until it is entered correctly. Fully offline: the check
 * runs against the salted hash in the local settings row. After 5 wrong PINs the screen locks
 * for 15 minutes (see PinLockout); the lockout survives process death, so relaunching the app
 * does not buy fresh guesses.
 */
@Composable
fun LockScreen(
    onUnlocked: () -> Unit,
    viewModel: SettingsViewModel = appViewModel { SettingsViewModel(it) },
) {
    var pin by rememberSaveable { mutableStateOf("") }
    var wrong by rememberSaveable { mutableStateOf(false) }
    val lockout by viewModel.lockoutUi.collectAsStateWithLifecycle()

    // Re-enable the screen on its own once the lockout expires, without another tap.
    LaunchedEffect(lockout.locked, lockout.remainingMinutes) {
        if (lockout.locked) {
            delay(lockout.remainingMinutes * 60_000L)
            viewModel.refreshLockout()
        }
    }

    Column(
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxSize()
            .padding(Spacing.lg),
    ) {
        GameDeskLockup(modifier = Modifier.padding(bottom = Spacing.xl))
        Text(
            text = stringResource(R.string.lock_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        OutlinedTextField(
            value = pin,
            onValueChange = {
                if (it.length <= 8 && it.all(Char::isDigit)) {
                    pin = it
                    wrong = false
                }
            },
            isError = wrong && !lockout.locked,
            singleLine = true,
            enabled = !lockout.locked,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = Spacing.md),
        )
        if (lockout.locked) {
            Text(
                text = stringResource(R.string.lock_locked_minutes, lockout.remainingMinutes.toInt()),
                style = MaterialTheme.typography.bodyMedium,
                color = GameDeskTokens.colors.danger,
            )
        } else if (wrong) {
            Text(
                text = stringResource(R.string.err_wrong_pin),
                style = MaterialTheme.typography.bodyMedium,
                color = GameDeskTokens.colors.danger,
            )
        }
        GDButton(
            text = stringResource(R.string.lock_unlock),
            onClick = {
                viewModel.unlock(pin) { ok ->
                    if (ok) onUnlocked() else wrong = true
                }
            },
            enabled = !lockout.locked && pin.length >= 4,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Spacing.md),
        )
    }
}
