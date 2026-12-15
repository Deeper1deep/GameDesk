package com.deeper.gamedesk.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * GameDesk's "quiet" building blocks. Where [GDCard] is a bordered box for one self-contained
 * thing, these are for lists and dense information: one tonal panel holds many rows separated by
 * hairlines, so a screen reads as a few confident surfaces instead of a pile of boxes.
 */
@Composable
fun isLightSurface(): Boolean = MaterialTheme.colorScheme.background.luminance() > 0.5f

/**
 * One borderless panel for a group of rows. Dark theme separates it by tone alone; light theme adds
 * a very soft shadow so the white panel lifts off the tinted page without a hard outline.
 */
@Composable
fun ListPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val light = isLightSurface()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = if (light) 1.dp else 0.dp,
        border = if (light) BorderStroke(1.dp, GameDeskTokens.colors.cardBorder.copy(alpha = 0.55f)) else null,
    ) {
        Column(content = content)
    }
}

/** A hairline between two rows of a [ListPanel], inset so it starts where the text starts. */
@Composable
fun PanelDivider(inset: Dp = 68.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = inset),
        thickness = 1.dp,
        color = GameDeskTokens.colors.cardBorder.copy(alpha = 0.6f),
    )
}

/** A small dot with a label. Lighter than [StatusPill]: use it inside dense rows. */
@Composable
fun StateLabel(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StatusIndicator(color = color, size = 7.dp)
        Text(text = text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** A rounded square that carries one icon: the anchor of a settings or list row. */
@Composable
fun TintedIcon(
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(MaterialTheme.shapes.small)
            .background(tint.copy(alpha = if (isLightSurface()) 0.12f else 0.18f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.55f))
    }
}

/**
 * The identity of a device type, drawn from plain shapes (original line art, no manufacturer
 * artwork): a tall console for PS5, a slanted slab for PS4, a wide slab for PS3, a rounded box with a
 * ring for Xbox, a monitor with a tower for PC, and a game controller for anything else.
 */
@Composable
fun DeviceGlyph(
    type: StationType,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    if (type == StationType.OTHER) {
        Icon(imageVector = Icons.Rounded.SportsEsports, contentDescription = null, tint = tint, modifier = modifier.size(size))
        return
    }
    Canvas(modifier = modifier.size(size).clearAndSetSemantics { }) {
        val w = this.size.width
        val h = this.size.height
        val line = w * 0.085f
        val stroke = Stroke(width = line, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (type) {
            StationType.PS5 -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.37f, h * 0.10f),
                    size = Size(w * 0.26f, h * 0.80f),
                    cornerRadius = CornerRadius(w * 0.10f),
                    style = stroke,
                )
                val left = Path().apply {
                    moveTo(w * 0.29f, h * 0.18f)
                    quadraticTo(w * 0.10f, h * 0.50f, w * 0.29f, h * 0.82f)
                }
                val right = Path().apply {
                    moveTo(w * 0.71f, h * 0.18f)
                    quadraticTo(w * 0.90f, h * 0.50f, w * 0.71f, h * 0.82f)
                }
                drawPath(left, tint, style = stroke)
                drawPath(right, tint, style = stroke)
            }
            StationType.PS4 -> {
                val slab = Path().apply {
                    moveTo(w * 0.32f, h * 0.26f)
                    lineTo(w * 0.92f, h * 0.26f)
                    lineTo(w * 0.68f, h * 0.74f)
                    lineTo(w * 0.08f, h * 0.74f)
                    close()
                }
                drawPath(slab, tint, style = stroke)
                drawLine(tint, Offset(w * 0.34f, h * 0.50f), Offset(w * 0.62f, h * 0.50f), strokeWidth = line, cap = StrokeCap.Round)
            }
            StationType.PS3 -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.08f, h * 0.30f),
                    size = Size(w * 0.84f, h * 0.40f),
                    cornerRadius = CornerRadius(w * 0.10f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.22f, h * 0.50f), Offset(w * 0.58f, h * 0.50f), strokeWidth = line, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.04f, center = Offset(w * 0.78f, h * 0.50f))
            }
            StationType.XBOX -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.14f, h * 0.14f),
                    size = Size(w * 0.72f, h * 0.72f),
                    cornerRadius = CornerRadius(w * 0.20f),
                    style = stroke,
                )
                drawCircle(tint, radius = w * 0.17f, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
            }
            StationType.PC -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.06f, h * 0.16f),
                    size = Size(w * 0.60f, h * 0.44f),
                    cornerRadius = CornerRadius(w * 0.07f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.36f, h * 0.62f), Offset(w * 0.36f, h * 0.80f), strokeWidth = line, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.22f, h * 0.82f), Offset(w * 0.50f, h * 0.82f), strokeWidth = line, cap = StrokeCap.Round)
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.74f, h * 0.26f),
                    size = Size(w * 0.20f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.05f),
                    style = stroke,
                )
                drawCircle(tint, radius = w * 0.03f, center = Offset(w * 0.84f, h * 0.38f))
            }
            else -> Unit
        }
    }
}

/** A device glyph on a soft rounded tile whose colour tells the state at a glance. */
@Composable
fun DeviceGlyphTile(
    type: StationType,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(MaterialTheme.shapes.small)
            .background(tint.copy(alpha = if (isLightSurface()) 0.12f else 0.18f)),
        contentAlignment = Alignment.Center,
    ) {
        DeviceGlyph(type = type, tint = tint, size = size * 0.58f)
    }
}

/** A small percentage change with an arrow. Arrow and sign both carry the direction, not colour alone. */
@Composable
fun DeltaChip(percent: Int, modifier: Modifier = Modifier, onDark: Boolean = false) {
    val tokens = GameDeskTokens.colors
    val up = percent >= 0
    val color = when {
        onDark -> Color.White
        up -> tokens.success
        else -> tokens.danger
    }
    val wash = if (onDark) Color.White.copy(alpha = 0.16f) else color.copy(alpha = 0.12f)
    Row(
        modifier = modifier.clip(CircleShape).background(wash).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = if (up) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = "${abs(percent)}%",
            style = MaterialTheme.typography.labelMedium,
            color = color,
        )
    }
}

/**
 * Percent change of [today] against the average of the days before it. Null when there is nothing
 * to compare with (no earlier sales), so the screen shows no arrow rather than an invented one.
 */
fun changeAgainstAverage(today: Long, earlier: List<Long>): Int? {
    if (earlier.isEmpty()) return null
    val average = earlier.sum().toDouble() / earlier.size
    if (average <= 0.0) return null
    return (((today - average) / average) * 100).roundToInt()
}

/**
 * A smooth line over time with a soft fill, a guide line and a marker on the latest value. Values
 * run oldest first; in right-to-left the oldest is on the right. [labels] has one entry per value
 * (an empty string hides it), so long ranges can label only some columns.
 */
@Composable
fun TrendChart(
    values: List<Long>,
    labels: List<String>,
    color: Color,
    labelColor: Color,
    spoken: String,
    modifier: Modifier = Modifier,
    height: Dp = 88.dp,
) {
    val grow = remember { Animatable(0f) }
    LaunchedEffect(values) {
        grow.snapTo(0f)
        grow.animateTo(1f, tween(durationMillis = 600))
    }
    Column(
        modifier = modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken },
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(height)) {
            val n = values.size
            if (n < 2) return@Canvas
            val rtl = layoutDirection == LayoutDirection.Rtl
            val peak = (values.maxOrNull() ?: 0L).coerceAtLeast(1L).toFloat()
            val top = 8.dp.toPx()
            val bottom = size.height - 2.dp.toPx()
            val usable = bottom - top
            val cell = size.width / n
            val points = values.mapIndexed { index, value ->
                val x = cell * (index + 0.5f)
                val fraction = (value.coerceAtLeast(0L) / peak) * grow.value
                Offset(if (rtl) size.width - x else x, bottom - usable * fraction)
            }
            val guide = labelColor.copy(alpha = 0.22f)
            drawLine(guide, Offset(0f, bottom), Offset(size.width, bottom), strokeWidth = 1.dp.toPx())
            drawLine(guide, Offset(0f, top + usable / 2f), Offset(size.width, top + usable / 2f), strokeWidth = 1.dp.toPx())

            fun curve(into: Path) {
                into.moveTo(points[0].x, points[0].y)
                for (i in 1 until points.size) {
                    val a = points[i - 1]
                    val b = points[i]
                    val mid = (a.x + b.x) / 2f
                    into.cubicTo(mid, a.y, mid, b.y, b.x, b.y)
                }
            }
            val fill = Path().also { path ->
                curve(path)
                path.lineTo(points.last().x, bottom)
                path.lineTo(points.first().x, bottom)
                path.close()
            }
            drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.32f), color.copy(alpha = 0f)), startY = top, endY = bottom))
            val lineOnly = Path().also { curve(it) }
            drawPath(lineOnly, color, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val last = points.last()
            drawCircle(color.copy(alpha = 0.25f), radius = 8.dp.toPx(), center = last)
            drawCircle(color, radius = 4.dp.toPx(), center = last)
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        // Crowded axis (narrow phone or large font): show every 2nd/3rd label, always keeping today.
        val slot = maxWidth / labels.size.coerceAtLeast(1)
        val need = 46.dp * LocalDensity.current.fontScale
        val step = kotlin.math.ceil((need / slot).toDouble()).toInt().coerceAtLeast(1)
        Row(modifier = Modifier.fillMaxWidth()) {
            labels.forEachIndexed { index, label ->
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (label.isNotEmpty() && (labels.size - 1 - index) % step == 0) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = labelColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.wrapContentWidth(unbounded = true),
                        )
                    }
                }
            }
        }
        }
    }
}

/** A square icon-only action, 48dp so it stays an easy target. [label] is read by screen readers. */
@Composable
fun SquareIconAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    container: Color = MaterialTheme.colorScheme.surfaceVariant,
) {
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(container)
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/** A segmented control: all choices visible at once, the picked one filled. Better than a row of buttons for 2-4 options. */
@Composable
fun <T> SegmentedControl(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(scheme.surfaceVariant.copy(alpha = 0.7f))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { option ->
            val picked = option == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(if (picked) scheme.primary else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(option) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label(option),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (picked) scheme.onPrimary else scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}


/** Facts on one line separated by dots. Each part is its own text, so Latin names never scramble the Arabic around them. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun MetaLine(parts: List<String>, modifier: Modifier = Modifier) {
    // Wraps onto a second line on a narrow screen instead of clipping a part of the text.
    FlowRow(modifier = modifier, verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        parts.forEachIndexed { index, part ->
            if (index > 0) {
                Text(text = "•", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                text = part,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** A small pill action: 36dp to look at, 48dp to touch. For the one obvious thing to do in a list row. */
@Composable
fun PillAction(text: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(scheme.primary)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = scheme.onPrimary, modifier = Modifier.size(18.dp))
            Text(text = text, style = MaterialTheme.typography.labelLarge, color = scheme.onPrimary, maxLines = 1)
        }
    }
}
