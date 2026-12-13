package com.deeper.gamedesk.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Sizes
import com.deeper.gamedesk.ui.theme.Spacing

/** One column of [BarChart]. [spoken] is what a screen reader hears for it. */
data class Bar(val value: Long, val label: String, val spoken: String)

/**
 * Columns over time, oldest first (so in Arabic the oldest is on the right). The last column is
 * "now" and is drawn solid; earlier ones are quieter. Negative values draw as empty.
 */
@Composable
fun BarChart(
    bars: List<Bar>,
    color: Color,
    labelColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 96.dp,
) {
    val peak = (bars.maxOfOrNull { it.value } ?: 0L).coerceAtLeast(1L)
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) { grow.animateTo(1f, tween(durationMillis = 500)) }
    val description = bars.joinToString("، ") { it.spoken }
    // Long ranges (a month) label every few columns so the text never collides.
    val step = if (bars.size <= 7) 1 else (bars.size + 5) / 6
    Column(
        modifier = modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(height),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(if (bars.size > 10) 2.dp else Spacing.sm),
        ) {
            bars.forEachIndexed { index, bar ->
                val fraction = (bar.value.coerceAtLeast(0L).toFloat() / peak) * grow.value
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            // A sliver keeps an empty day visible as a day.
                            .fillMaxHeight(fraction.coerceIn(0.03f, 1f))
                            .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                            .background(if (index == bars.lastIndex) color else color.copy(alpha = 0.40f)),
                    )
                }
            }
        }
        if (step == 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                bars.forEach { bar ->
                    Text(
                        text = bar.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = labelColor,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                bars.filterIndexed { index, _ -> index % step == 0 }.forEach { bar ->
                    Text(text = bar.label, style = MaterialTheme.typography.labelSmall, color = labelColor)
                }
            }
        }
    }
}

/** A labelled amount with a bar showing its share of the largest amount in the same list. */
@Composable
fun ShareBar(
    label: String,
    value: String,
    fraction: Float,
    color: Color,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = label, style = MaterialTheme.typography.titleSmall)
                if (supporting != null) {
                    Text(
                        text = supporting,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(text = value, style = MaterialTheme.typography.titleSmall)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            val shown = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
            if (shown > 0f) {
                Box(modifier = Modifier.fillMaxWidth(shown).fillMaxHeight().clip(CircleShape).background(color))
            }
        }
    }
}

/** The first letter of a name on a tinted square: a quick anchor for people and products in lists. */
@Composable
fun Monogram(name: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(Sizes.logo)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.primaryContainer)
            // Decoration only: the full name is always written next to it.
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = name.trim().take(1),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

/** A big square-ish shortcut: an icon over its name. */
@Composable
fun ActionTile(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(
            modifier = Modifier
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = Spacing.md, horizontal = Spacing.xs),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = GameDeskTokens.colors.accentText)
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
