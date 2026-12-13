package com.deeper.gamedesk.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import com.deeper.gamedesk.ui.theme.GDText
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Motion
import com.deeper.gamedesk.ui.theme.rememberReducedMotion

/**
 * The big timer of a session. [text] is already formatted (see Formatting.duration) and is drawn
 * left-to-right in a monospaced face. Only the colour animates, and only when the tone changes.
 */
@Composable
fun SessionTimer(
    text: String,
    tone: TimerTone,
    modifier: Modifier = Modifier,
    label: String? = null,
    compact: Boolean = false,
) {
    val tokens = GameDeskTokens.colors
    val target = when (tone) {
        TimerTone.NORMAL -> MaterialTheme.colorScheme.onSurface
        TimerTone.WARNING, TimerTone.PAUSED -> tokens.warning
        TimerTone.DONE, TimerTone.OVERTIME -> tokens.danger
        TimerTone.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val color by animateColorAsState(
        targetValue = target,
        animationSpec = Motion.spec<Color>(rememberReducedMotion(), Motion.FAST_MS),
        label = "timerColor",
    )
    Column(modifier = modifier.semantics(mergeDescendants = true) {}) {
        if (label != null) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(text = text, style = if (compact) GDText.timerCompact else GDText.timerHero, color = color)
    }
}
