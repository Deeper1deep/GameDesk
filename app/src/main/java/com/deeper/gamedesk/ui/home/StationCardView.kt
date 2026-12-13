package com.deeper.gamedesk.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.ui.common.CardTone
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.KeyValueRow
import com.deeper.gamedesk.ui.common.SessionTimer
import com.deeper.gamedesk.ui.common.StatusPill
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.common.timerTone
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Sizes
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * One station on the dashboard. The card adapts to the station's state and only offers the actions
 * that make sense in it: a free station can start, a running one can pause or finish, a paused one
 * can resume or finish, and one in maintenance offers nothing.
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

    GDCard(modifier = modifier.fillMaxWidth(), tone = tone) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = card.station.name,
                    style = MaterialTheme.typography.titleLarge,
                    color = scheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.station_number_and_type, card.station.number, card.station.type.label()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            StatusPill(text = stateText, color = stateColor)
        }

        if (session != null) {
            StationTimer(card)
            val customer = session.customerName
            if (!customer.isNullOrBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(Sizes.iconSm),
                    )
                    Text(text = customer, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                }
            }
            Text(
                text = stringResource(
                    R.string.label_rate_per_hour,
                    Formatting.moneyWithSymbol(Money(session.hourlyRateMinor), symbol),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
            // The running bill: play time plus the products added so far.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(scheme.surfaceVariant)
                    .padding(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                KeyValueRow(
                    label = stringResource(R.string.home_card_play_charge),
                    value = Formatting.moneyWithSymbol(Money(card.playChargeMinor), symbol),
                )
                if (card.itemsMinor > 0) {
                    KeyValueRow(
                        label = stringResource(R.string.home_card_products),
                        value = Formatting.moneyWithSymbol(Money(card.itemsMinor), symbol),
                    )
                }
                HorizontalDivider(color = tokens.cardBorder)
                KeyValueRow(
                    label = stringResource(R.string.home_card_bill_total),
                    value = Formatting.moneyWithSymbol(Money(card.playChargeMinor + card.itemsMinor), symbol),
                    emphasized = true,
                )
            }
        } else if (card.state != CardState.MAINTENANCE) {
            Text(
                text = stringResource(
                    R.string.label_rate_per_hour,
                    Formatting.moneyWithSymbol(Money(card.station.hourlyRateMinor), symbol),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        }

        when (card.state) {
            CardState.AVAILABLE -> GDButton(
                text = stringResource(R.string.action_start),
                onClick = onStart,
                icon = Icons.Rounded.PlayArrow,
                modifier = Modifier.fillMaxWidth(),
            )
            CardState.RUNNING -> Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                GDButton(
                    text = stringResource(R.string.action_pause),
                    onClick = onPause,
                    style = GDButtonStyle.SECONDARY,
                    icon = Icons.Rounded.Pause,
                    modifier = Modifier.weight(1f),
                )
                GDButton(
                    text = stringResource(R.string.action_finish),
                    onClick = onFinish,
                    style = GDButtonStyle.DANGER,
                    icon = Icons.Rounded.Stop,
                    modifier = Modifier.weight(1f),
                )
            }
            CardState.PAUSED -> Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                GDButton(
                    text = stringResource(R.string.action_resume),
                    onClick = onResume,
                    icon = Icons.Rounded.PlayArrow,
                    modifier = Modifier.weight(1f),
                )
                GDButton(
                    text = stringResource(R.string.action_finish),
                    onClick = onFinish,
                    style = GDButtonStyle.DANGER,
                    icon = Icons.Rounded.Stop,
                    modifier = Modifier.weight(1f),
                )
            }
            CardState.MAINTENANCE -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Build,
                    contentDescription = null,
                    tint = tokens.danger,
                    modifier = Modifier.size(Sizes.iconSm),
                )
                Text(
                    text = stringResource(R.string.station_in_maintenance),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.danger,
                )
            }
        }

        // Products can be added to any open session. A planned session can also be extended: while
        // it runs, while it is paused, and after it stopped at its planned end.
        val canExtend = session != null && card.plannedMillis != null
        if (session != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                GDButton(
                    text = stringResource(R.string.action_add_products),
                    onClick = onItems,
                    style = GDButtonStyle.OUTLINE,
                    icon = Icons.Rounded.ShoppingCart,
                    compact = true,
                    modifier = Modifier.weight(1f),
                )
                if (canExtend) {
                    GDButton(
                        text = stringResource(R.string.action_extend),
                        onClick = onExtend,
                        style = GDButtonStyle.OUTLINE,
                        icon = Icons.Rounded.Schedule,
                        compact = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/**
 * The big timer of a station with a session. An open-ended session counts up. A session with a
 * planned duration counts DOWN, turns amber in the last minutes and red when the time is over,
 * then shows the overtime with a plus sign. The elapsed time stays visible underneath.
 */
@Composable
private fun StationTimer(card: StationCard) {
    val remaining = card.remainingMillis
    val tone = timerTone(remaining, paused = card.state == CardState.PAUSED)

    if (remaining == null) {
        SessionTimer(
            text = Formatting.duration(card.activeMillis),
            tone = tone,
            label = stringResource(R.string.label_elapsed),
        )
        return
    }

    val labelRes = when {
        remaining > 0 -> R.string.label_time_left
        card.state == CardState.RUNNING && remaining < 0 -> R.string.label_overtime
        else -> R.string.label_time_up
    }
    SessionTimer(
        text = if (remaining >= 0) Formatting.duration(remaining) else "+" + Formatting.duration(-remaining),
        tone = tone,
        label = stringResource(labelRes),
    )
    Text(
        text = stringResource(R.string.label_elapsed) + ": " + Formatting.duration(card.activeMillis),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
