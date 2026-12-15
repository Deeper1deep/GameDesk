package com.deeper.gamedesk.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Sizes
import com.deeper.gamedesk.ui.theme.Spacing

/** How a card sits on the screen. Only [LIVE] is colourful: it marks something happening now. */
enum class CardTone { SURFACE, RAISED, OUTLINED, LIVE }

/** The app's standard card: a themed surface, a hairline border, consistent padding. */
@Composable
fun GDCard(
    modifier: Modifier = Modifier,
    tone: CardTone = CardTone.SURFACE,
    onClick: (() -> Unit)? = null,
    contentPadding: Dp = Spacing.lg,
    spacing: Dp = Spacing.md,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val tokens = GameDeskTokens.colors
    val container = when (tone) {
        CardTone.SURFACE -> scheme.surface
        CardTone.RAISED -> scheme.surfaceVariant
        CardTone.OUTLINED -> Color.Transparent
        CardTone.LIVE -> tokens.liveWash.compositeOver(scheme.surface)
    }
    val light = isLightSurface()
    // Depth, not outlines: dark surfaces separate by tone alone, light ones by a whisper of shadow.
    val border = when (tone) {
        CardTone.RAISED -> null
        CardTone.LIVE -> BorderStroke(1.dp, scheme.primary.copy(alpha = 0.55f))
        CardTone.SURFACE -> if (light) BorderStroke(1.dp, tokens.cardBorder.copy(alpha = 0.55f)) else null
        CardTone.OUTLINED -> BorderStroke(1.dp, tokens.cardBorder)
    }
    val tappable = if (onClick != null) {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = container,
        contentColor = scheme.onSurface,
        border = border,
        shadowElevation = if (light && tone == CardTone.SURFACE) 1.dp else 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(tappable)
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content,
        )
    }
}

/** A small round dot. Never the only signal of a state: it always sits next to a text label. */
@Composable
fun StatusIndicator(color: Color, modifier: Modifier = Modifier, size: Dp = Sizes.statusDot) {
    Spacer(modifier = modifier.size(size).clip(CircleShape).background(color))
}

/** A small rounded label for a status (available, running, paused...). */
@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.10f))
            .padding(horizontal = 10.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StatusIndicator(color = color, size = 7.dp)
        Text(text = text, color = color, style = MaterialTheme.typography.labelMedium)
    }
}

enum class GDButtonStyle { PRIMARY, SECONDARY, DANGER, DANGER_TONAL, OUTLINE, TEXT }

/**
 * A big, easy-to-hit button for use during a busy shift. While [loading] it shows a spinner and
 * ignores taps, so a slow save can never be sent twice.
 */
@Composable
fun GDButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: GDButtonStyle = GDButtonStyle.PRIMARY,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    loading: Boolean = false,
    compact: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val tokens = GameDeskTokens.colors
    val shape = MaterialTheme.shapes.medium
    val sized = modifier.heightIn(min = if (compact) Sizes.compactButtonHeight else Sizes.primaryButtonHeight)
    val guardedClick: () -> Unit = { if (!loading) onClick() }
    val label: @Composable RowScope.() -> Unit = {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(Sizes.iconSm),
                strokeWidth = 2.dp,
                color = LocalContentColor.current,
            )
            Spacer(modifier = Modifier.width(Spacing.sm))
        } else if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(Sizes.iconSm))
            Spacer(modifier = Modifier.width(Spacing.sm))
        }
        Text(
            text = text,
            style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
    }
    val padding = androidx.compose.foundation.layout.PaddingValues(horizontal = if (compact) 12.dp else 24.dp, vertical = 8.dp)
    when (style) {
        GDButtonStyle.PRIMARY, GDButtonStyle.SECONDARY, GDButtonStyle.DANGER, GDButtonStyle.DANGER_TONAL -> {
            val container = when (style) {
                GDButtonStyle.PRIMARY -> scheme.primary
                GDButtonStyle.SECONDARY -> scheme.primaryContainer
                GDButtonStyle.DANGER_TONAL -> tokens.danger.copy(alpha = 0.14f).compositeOver(scheme.surface)
                else -> tokens.dangerSolid
            }
            val content = when (style) {
                GDButtonStyle.PRIMARY -> scheme.onPrimary
                GDButtonStyle.SECONDARY -> scheme.onPrimaryContainer
                GDButtonStyle.DANGER_TONAL -> tokens.danger
                else -> Color.White
            }
            Button(
                onClick = guardedClick,
                modifier = sized,
                enabled = enabled,
                shape = shape,
                contentPadding = padding,
                colors = ButtonDefaults.buttonColors(
                    containerColor = container,
                    contentColor = content,
                    disabledContainerColor = scheme.onSurface.copy(alpha = 0.12f),
                    disabledContentColor = scheme.onSurface.copy(alpha = 0.38f),
                ),
                content = label,
            )
        }
        GDButtonStyle.OUTLINE -> OutlinedButton(
            onClick = guardedClick,
            modifier = sized,
            enabled = enabled,
            shape = shape,
            contentPadding = padding,
            border = BorderStroke(1.dp, if (enabled) scheme.outline else scheme.onSurface.copy(alpha = 0.12f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.onSurface),
            content = label,
        )
        GDButtonStyle.TEXT -> TextButton(
            onClick = guardedClick,
            modifier = sized,
            enabled = enabled,
            shape = shape,
            contentPadding = padding,
            colors = ButtonDefaults.textButtonColors(contentColor = tokens.accentText),
            content = label,
        )
    }
}

/** A labelled number on a screen. Kept for compact summaries; [MetricCard] adds an icon. */
@Composable
fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    accent: Color = MaterialTheme.colorScheme.onSurface,
) {
    GDCard(modifier = modifier, tone = CardTone.RAISED, contentPadding = Spacing.md, spacing = Spacing.xs) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = accent,
        )
        if (caption != null) {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A single-choice group of chips that wraps onto further lines, so no option is ever hidden off-screen. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceRow(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(option) },
                label = { Text(text = label(option), style = MaterialTheme.typography.labelLarge) },
                leadingIcon = if (isSelected) {
                    { Icon(imageVector = Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(Sizes.iconSm)) }
                } else {
                    null
                },
                shape = CircleShape,
                border = null,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = scheme.surfaceVariant.copy(alpha = 0.7f),
                    selectedContainerColor = scheme.primary,
                    selectedLabelColor = scheme.onPrimary,
                    selectedLeadingIconColor = scheme.onPrimary,
                ),
            )
        }
    }
}
