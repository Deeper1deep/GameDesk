package com.deeper.gamedesk.ui.stations

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.ui.common.AppScreenHeader
import com.deeper.gamedesk.ui.common.CardTone
import com.deeper.gamedesk.ui.common.ChipOption
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.FilterChips
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.LoadingState
import com.deeper.gamedesk.ui.common.StatusPill
import com.deeper.gamedesk.ui.common.TimerTone
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.common.timerTone
import com.deeper.gamedesk.ui.home.CardState
import com.deeper.gamedesk.ui.home.StationCard
import com.deeper.gamedesk.ui.theme.GDText
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

/** Which devices the list shows. A paused session still counts as working. */
internal enum class DeviceFilter { ALL, RUNNING, AVAILABLE, MAINTENANCE }

private fun DeviceFilter.matches(card: StationCard): Boolean = when (this) {
    DeviceFilter.ALL -> true
    DeviceFilter.RUNNING -> card.state == CardState.RUNNING || card.state == CardState.PAUSED
    DeviceFilter.AVAILABLE -> card.state == CardState.AVAILABLE
    DeviceFilter.MAINTENANCE -> card.state == CardState.MAINTENANCE
}

/**
 * The Devices tab: one row per device, with its picture, its hourly price, its state and, while a
 * session runs, the live time on it. The state filters narrow the list; adding a device is the
 * button pinned under it. A row opens that device's type, where it is edited, started,
 * archived, and where the type's picture is changed.
 */
@Composable
internal fun DeviceListContent(
    cards: List<StationCard>,
    images: DeviceImages,
    symbol: String,
    settled: Boolean,
    onOpen: (Station) -> Unit,
    onAddStation: () -> Unit,
) {
    var filter by rememberSaveable { mutableStateOf(DeviceFilter.ALL) }

    val active = remember(cards) { cards.filter { !it.station.archived } }
    val shown = remember(active, filter) {
        active.filter { card -> filter.matches(card) }.sortedWith(
            compareBy<StationCard>(
                { StationTypeDisplayOrder.indexOf(it.station.type) },
                { it.station.number },
                { it.station.id },
            ),
        )
    }
    val options = listOf(
        ChipOption(DeviceFilter.ALL, stringResource(R.string.home_filter_all), active.size),
        ChipOption(
            DeviceFilter.RUNNING,
            stringResource(R.string.devices_state_running),
            active.count { DeviceFilter.RUNNING.matches(it) },
        ),
        ChipOption(
            DeviceFilter.AVAILABLE,
            stringResource(R.string.state_available),
            active.count { DeviceFilter.AVAILABLE.matches(it) },
        ),
        ChipOption(
            DeviceFilter.MAINTENANCE,
            stringResource(R.string.state_maintenance),
            active.count { DeviceFilter.MAINTENANCE.matches(it) },
        ),
    )

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(
                start = Spacing.lg,
                end = Spacing.lg,
                top = Spacing.lg,
                bottom = Spacing.md,
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            item(key = "header") {
                AppScreenHeader(
                    title = stringResource(R.string.nav_stations),
                    subtitle = stringResource(R.string.stations_active_count, active.size),
                )
            }
            item(key = "filters") {
                FilterChips(options = options, selected = filter, onSelect = { filter = it })
            }
            if (active.isEmpty()) {
                item(key = "empty") {
                    if (!settled) {
                        LoadingState()
                    } else {
                        EmptyState(
                            icon = Icons.Rounded.SportsEsports,
                            title = stringResource(R.string.stations_empty_title),
                            message = stringResource(R.string.stations_empty_message),
                            actionLabel = stringResource(R.string.action_add_station),
                            onAction = onAddStation,
                        )
                    }
                }
            } else if (shown.isEmpty()) {
                item(key = "no-results") {
                    EmptyState(
                        icon = Icons.Rounded.Search,
                        title = stringResource(R.string.stations_no_results_title),
                        message = stringResource(R.string.stations_no_results_message),
                        actionLabel = stringResource(R.string.home_filter_all),
                        onAction = { filter = DeviceFilter.ALL },
                    )
                }
            } else {
                items(shown, key = { it.station.id }) { card ->
                    DeviceListRow(
                        card = card,
                        images = images,
                        symbol = symbol,
                        onClick = { onOpen(card.station) },
                    )
                }
            }
        }
        GDButton(
            text = stringResource(R.string.action_add_station),
            onClick = onAddStation,
            icon = Icons.Rounded.Add,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm, bottom = Spacing.lg),
        )
    }
}

/** One device: picture, name, hourly price, the state pill and the live time of an open session. */
@Composable
private fun DeviceListRow(
    card: StationCard,
    images: DeviceImages,
    symbol: String,
    onClick: () -> Unit,
) {
    val tokens = GameDeskTokens.colors
    val scheme = MaterialTheme.colorScheme
    val (stateText, stateColor) = when (card.state) {
        CardState.AVAILABLE -> stringResource(R.string.state_available) to tokens.success
        CardState.RUNNING -> stringResource(R.string.devices_state_running) to tokens.success
        CardState.PAUSED -> stringResource(R.string.devices_state_stopped) to tokens.warning
        CardState.MAINTENANCE -> stringResource(R.string.state_maintenance) to tokens.accentText
    }
    val tone = when (card.state) {
        CardState.RUNNING -> CardTone.LIVE
        CardState.MAINTENANCE -> CardTone.OUTLINED
        else -> CardTone.SURFACE
    }
    val remaining = card.remainingMillis
    val timerColor = when (timerTone(remaining, paused = card.state == CardState.PAUSED)) {
        TimerTone.NORMAL -> scheme.onSurface
        TimerTone.WARNING, TimerTone.PAUSED -> tokens.warning
        TimerTone.DONE, TimerTone.OVERTIME -> tokens.danger
        TimerTone.IDLE -> scheme.onSurfaceVariant
    }

    GDCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        tone = tone,
        contentPadding = Spacing.md,
        spacing = Spacing.sm,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 96.dp, height = 72.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(scheme.scrim),
                contentAlignment = Alignment.Center,
            ) {
                DeviceTypeImage(type = card.station.type, images = images, modifier = Modifier.fillMaxSize())
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Text(
                    text = stringResource(
                        R.string.station_number_and_type,
                        card.station.number,
                        card.station.type.label(),
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                )
                Text(
                    text = stringResource(
                        R.string.label_rate_per_hour,
                        Formatting.moneyWithSymbol(Money(card.station.hourlyRateMinor), symbol),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
                if (card.session != null) {
                    Text(
                        text = Formatting.duration(remaining ?: card.activeMillis),
                        style = GDText.timerCompact,
                        color = timerColor,
                    )
                }
            }
            StatusPill(text = stateText, color = stateColor)
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
            )
        }
    }
}
