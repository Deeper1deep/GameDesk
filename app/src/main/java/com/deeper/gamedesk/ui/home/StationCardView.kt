package com.deeper.gamedesk.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.ui.common.CardTone
import com.deeper.gamedesk.ui.common.DeviceGlyphTile
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.SquareIconAction
import com.deeper.gamedesk.ui.common.StateLabel
import com.deeper.gamedesk.ui.common.TimerTone
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.common.timerTone
import com.deeper.gamedesk.ui.theme.GDText
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * A device with a session, drawn compactly: identity and live timer on top, the running bill in a
 * single strip, and one row of actions. The card only offers what makes sense in its state: a
 * running one can pause or finish, a paused one can resume or finish. Products can be added to any
 * open session, and a planned session can also be extended.
 */
@Composable
internal fun StationCardView(
    card: StationCard,
    symbol: String,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    onExtend: () -> Unit,
    onItems: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = GameDeskTokens.colors
    val scheme = MaterialTheme.colorScheme
    val (stateText, stateColor) = when (card.state) {
        CardState.AVAILABLE -> stringResource(R.string.state_available) to tokens.success
        CardState.RUNNING -> stringResource(R.string.state_running) to tokens.accentText
        CardState.PAUSED -> stringResource(R.string.state_paused) to tokens.warning
        CardState.MAINTENANCE -> stringResource(R.string.state_maintenance) to tokens.danger
    }
    val tone = when (card.state) {
        CardState.RUNNING -> CardTone.LIVE
        CardState.MAINTENANCE -> CardTone.OUTLINED
        else -> CardTone.SURFACE
    }
    val session = card.session
    val remaining = card.remainingMillis
    val timerTone = timerTone(remaining, paused = card.state == CardState.PAUSED)
    val timerColor = when (timerTone) {
        TimerTone.NORMAL -> scheme.onSurface
        TimerTone.WARNING, TimerTone.PAUSED -> tokens.warning
        TimerTone.DONE, TimerTone.OVERTIME -> tokens.danger
        TimerTone.IDLE -> scheme.onSurfaceVariant
    }
    // An open session counts up; a planned one counts down, then shows the overtime with a plus.
    val timerText = when {
        remaining == null -> Formatting.duration(card.activeMillis)
        remaining >= 0 -> Formatting.duration(remaining)
        else -> "+" + Formatting.duration(-remaining)
    }
    val timerLabel = when {
        remaining == null -> R.string.label_elapsed
        remaining > 0 -> R.string.label_time_left
        card.state == CardState.RUNNING && remaining < 0 -> R.string.label_overtime
        else -> R.string.label_time_up
    }

    GDCard(
        modifier = modifier.fillMaxWidth(),
        tone = tone,
        contentPadding = Spacing.md,
        spacing = Spacing.md,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            DeviceGlyphTile(type = card.station.type, tint = stateColor)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = card.station.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val customer = session?.customerName
                Text(
                    text = if (!customer.isNullOrBlank()) customer else card.station.type.label(),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                StateLabel(text = stateText, color = stateColor)
            }
            if (session != null) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = timerText,
                        style = GDText.timerCompact.copy(textDirection = TextDirection.Ltr),
                        color = timerColor,
                        maxLines = 1,
                    )
                    Text(
                        text = stringResource(timerLabel),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }

        if (session != null) {
            BillStrip(card = card, symbol = symbol)
        }

        when (card.state) {
            CardState.AVAILABLE -> GDButton(
                text = stringResource(R.string.action_start),
                onClick = onStart,
                icon = Icons.Rounded.PlayArrow,
                modifier = Modifier.fillMaxWidth(),
            )
            CardState.RUNNING, CardState.PAUSED -> BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                // One row when there is room; on a small phone or with large text the actions
                // reflow instead of squeezing their labels into several lines.
                val fontScale = LocalDensity.current.fontScale
                val roomy = maxWidth >= 340.dp && fontScale <= 1.15f
                val tight = maxWidth < 300.dp || fontScale > 1.3f
                val main: @Composable (Modifier) -> Unit = { m ->
                    if (card.state == CardState.RUNNING) {
                        GDButton(
                            text = stringResource(R.string.action_pause),
                            onClick = onPause,
                            style = GDButtonStyle.SECONDARY,
                            icon = Icons.Rounded.Pause,
                            compact = true,
                            modifier = m,
                        )
                    } else {
                        GDButton(
                            text = stringResource(R.string.action_resume),
                            onClick = onResume,
                            icon = Icons.Rounded.PlayArrow,
                            compact = true,
                            modifier = m,
                        )
                    }
                }
                val finish: @Composable (Modifier) -> Unit = { m ->
                    GDButton(
                        text = stringResource(R.string.action_finish),
                        onClick = onFinish,
                        style = GDButtonStyle.DANGER_TONAL,
                        icon = Icons.Rounded.Stop,
                        compact = true,
                        modifier = m,
                    )
                }
                val extras: @Composable () -> Unit = {
                    SquareIconAction(
                        icon = Icons.Rounded.ShoppingCart,
                        label = stringResource(R.string.action_add_products),
                        onClick = onItems,
                    )
                    if (card.plannedMillis != null) {
                        SquareIconAction(
                            icon = Icons.Rounded.Schedule,
                            label = stringResource(R.string.action_extend),
                            onClick = onExtend,
                        )
                    }
                }
                if (roomy) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        main(Modifier.weight(1.4f))
                        finish(Modifier.weight(1f))
                        extras()
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        if (tight) {
                            main(Modifier.fillMaxWidth())
                            finish(Modifier.fillMaxWidth())
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                                main(Modifier.weight(1f))
                                finish(Modifier.weight(1f))
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) { extras() }
                    }
                }
            }
            CardState.MAINTENANCE -> Unit
        }
    }
}

/** The running bill in one strip: what makes it up on the start side, the total on the end side. */
@Composable
private fun BillStrip(card: StationCard, symbol: String) {
    val scheme = MaterialTheme.colorScheme
    fun money(minor: Long) = Formatting.moneyWithSymbol(Money(minor), symbol)
    val session = card.session ?: return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(scheme.surfaceVariant.copy(alpha = 0.7f))
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.label_rate_per_hour, money(session.hourlyRateMinor)),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.home_card_play_charge) + " " + money(card.playChargeMinor) +
                    if (card.itemsMinor > 0) " • " + stringResource(R.string.home_card_products) + " " + money(card.itemsMinor) else "",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = stringResource(R.string.home_card_bill_total),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
            Text(
                text = money(card.playChargeMinor + card.itemsMinor),
                style = GDText.figureSmall,
                color = scheme.onSurface,
                maxLines = 1,
            )
        }
    }
}
