package com.deeper.gamedesk.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GameDeskLockup
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.staff.GatePage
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

    val enabled = !lockout.locked
    val submit = {
        viewModel.unlock(pin) { ok ->
            if (ok) {
                onUnlocked()
            } else {
                wrong = true
                pin = ""
            }
        }
    }

    GatePage {
        GameDeskLockup(modifier = Modifier.padding(bottom = Spacing.xl))
        Text(
            text = stringResource(R.string.lock_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        PinDots(length = pin.length, error = wrong && enabled)
        // A fixed place for the message, so the keys do not jump when it appears.
        Box(modifier = Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
            val message = when {
                lockout.locked -> stringResource(R.string.lock_locked_minutes, lockout.remainingMinutes.toInt())
                wrong -> stringResource(R.string.err_wrong_pin)
                else -> null
            }
            if (message != null) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = GameDeskTokens.colors.danger,
                    textAlign = TextAlign.Center,
                )
            }
        }
        PinPad(
            enabled = enabled,
            onDigit = {
                if (pin.length < MAX_PIN) {
                    pin += it
                    wrong = false
                }
            },
            onDelete = { pin = pin.dropLast(1) },
            onClear = { pin = "" },
        )
        GDButton(
            text = stringResource(R.string.lock_unlock),
            onClick = submit,
            enabled = enabled && pin.length >= MIN_PIN,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Spacing.lg),
        )
    }
}

internal const val MIN_PIN = 4
internal const val MAX_PIN = 8

/** One dot per typed digit, over at least the four places every PIN has. The digits never show. */
@Composable
internal fun PinDots(length: Int, error: Boolean) {
    val description = stringResource(R.string.lock_digits_entered, length)
    val filled = MaterialTheme.colorScheme.primary
    val outline = if (error) GameDeskTokens.colors.danger else MaterialTheme.colorScheme.outline
    Row(
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        modifier = Modifier
            .padding(vertical = Spacing.lg)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        repeat(maxOf(MIN_PIN, length)) { index ->
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .then(
                        if (index < length) Modifier.background(filled)
                        else Modifier.border(2.dp, outline, CircleShape),
                    ),
            )
        }
    }
}

@Composable
internal fun PinPad(enabled: Boolean, onDigit: (String) -> Unit, onDelete: () -> Unit, onClear: () -> Unit) {
    // Keypads read 1-2-3 from the left, in Arabic too.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth(),
        ) {
            listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9")).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    row.forEach { digit ->
                        PinKey(enabled, { onDigit(digit) }, Modifier.weight(1f)) { KeyText(digit) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                val clear = stringResource(R.string.lock_clear)
                PinKey(enabled, onClear, Modifier.weight(1f).semantics { contentDescription = clear }) {
                    Icon(imageVector = Icons.Rounded.Close, contentDescription = null)
                }
                PinKey(enabled, { onDigit("0") }, Modifier.weight(1f)) { KeyText("0") }
                val delete = stringResource(R.string.lock_delete)
                PinKey(enabled, onDelete, Modifier.weight(1f).semantics { contentDescription = delete }) {
                    Icon(imageVector = Icons.AutoMirrored.Rounded.Backspace, contentDescription = null)
                }
            }
        }
    }
}

@Composable
private fun KeyText(text: String) {
    Text(text = text, style = MaterialTheme.typography.headlineSmall)
}

@Composable
private fun PinKey(enabled: Boolean, onClick: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (enabled) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        },
        modifier = modifier.height(64.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}
