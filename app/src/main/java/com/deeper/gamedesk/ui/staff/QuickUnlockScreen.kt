package com.deeper.gamedesk.ui.staff

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GameDeskLockup
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.settings.MAX_PIN
import com.deeper.gamedesk.ui.settings.MIN_PIN
import com.deeper.gamedesk.ui.settings.PinDots
import com.deeper.gamedesk.ui.settings.PinPad
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing
import kotlinx.coroutines.delay

/**
 * Shown when a signed-in session is locked (idle timeout, reboot, "lock now"). It deliberately shows
 * no employee name, role, shop figure or any business data: only the keypad. The quick PIN resumes
 * the same employee; "Switch user" abandons the session for the full phone + passcode sign-in.
 */
@Composable
fun QuickUnlockScreen(
    pinAvailable: Boolean,
    viewModel: QuickAccessViewModel = appViewModel { QuickAccessViewModel(it) },
) {
    var pin by rememberSaveable { mutableStateOf("") }
    var errorRes by rememberSaveable { mutableStateOf<Int?>(null) }
    val lockoutMillis by viewModel.lockoutMillis.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { viewModel.refresh() }
    // Re-enable on its own when a lockout runs out.
    LaunchedEffect(lockoutMillis) {
        if (lockoutMillis > 0) {
            delay(lockoutMillis.coerceAtMost(60_000L) + 200L)
            viewModel.refresh()
        }
    }
    val enabled = pinAvailable && lockoutMillis <= 0L

    GatePage {
        GameDeskLockup(modifier = Modifier.padding(bottom = Spacing.xl))
        Text(
            text = stringResource(R.string.quick_unlock_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        PinDots(length = pin.length, error = errorRes != null && enabled)
        Box(modifier = Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
            val message = when {
                !pinAvailable -> stringResource(R.string.quick_unlock_no_pin)
                lockoutMillis > 0 -> stringResource(
                    R.string.quick_unlock_locked_seconds,
                    ((lockoutMillis + 999L) / 1000L).toInt(),
                )
                errorRes != null -> stringResource(errorRes!!)
                else -> null
            }
            if (message != null) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (pinAvailable) GameDeskTokens.colors.danger else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        PinPad(
            enabled = enabled,
            onDigit = {
                if (pin.length < MAX_PIN) {
                    pin += it
                    errorRes = null
                }
            },
            onDelete = { pin = pin.dropLast(1) },
            onClear = { pin = "" },
        )
        GDButton(
            text = stringResource(R.string.lock_unlock),
            onClick = {
                val typed = pin
                pin = ""
                viewModel.unlock(typed) { error -> errorRes = error }
            },
            enabled = enabled && pin.length >= MIN_PIN,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Spacing.lg),
        )
        TextButton(onClick = viewModel::switchUser, modifier = Modifier.padding(top = Spacing.md)) {
            Text(stringResource(R.string.quick_switch_user))
        }
    }
}
