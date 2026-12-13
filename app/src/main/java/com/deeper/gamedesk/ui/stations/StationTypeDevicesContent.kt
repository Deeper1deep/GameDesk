package com.deeper.gamedesk.ui.stations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.ui.common.AppScreenHeader
import com.deeper.gamedesk.ui.common.ChipOption
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.FilterChips
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.LoadingState
import com.deeper.gamedesk.ui.common.SearchField
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.Spacing

private fun sortLabelRes(sort: StationSort): Int = when (sort) {
    StationSort.NUMBER -> R.string.stations_sort_number
    StationSort.NAME -> R.string.stations_sort_name
    StationSort.PRICE -> R.string.stations_sort_price
}

/**
 * The devices of one type, with everything the Devices tab always offered: search, status filter and
 * sort order, and on every card the price, the status, edit, and start a session. Adding a device
 * is the screen's add button; archiving is in the edit form.
 */
@Composable
internal fun StationTypeDevicesContent(
    type: StationType,
    stations: List<Station>,
    symbol: String,
    settled: Boolean,
    images: DeviceImages,
    onBack: () -> Unit,
    onEdit: (Station) -> Unit,
    onStart: (Station) -> Unit,
    onAddStation: () -> Unit,
    onChangePhoto: () -> Unit,
    onResetPhoto: () -> Unit,
) {
    var query by rememberSaveable(type) { mutableStateOf("") }
    var statusFilter by rememberSaveable(type) { mutableStateOf(StationStatusFilter.ALL) }
    var sort by rememberSaveable(type) { mutableStateOf(StationSort.NUMBER) }

    val ofType = remember(stations, type) { stations.ofType(type) }
    val shown = remember(ofType, query, statusFilter, sort) { ofType.forManagement(query, statusFilter, type, sort) }
    val summary = remember(ofType) { ofType.summary() }
    val statusOptions = listOf(
        ChipOption(StationStatusFilter.ALL, stringResource(R.string.home_filter_all), ofType.size),
        ChipOption(StationStatusFilter.AVAILABLE, stringResource(R.string.state_available), ofType.count { StationStatusFilter.AVAILABLE.matches(it) }),
        ChipOption(StationStatusFilter.MAINTENANCE, stringResource(R.string.state_maintenance), ofType.count { StationStatusFilter.MAINTENANCE.matches(it) }),
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        // Room under the last card for the add button and the bottom bar.
        contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item(key = "header") {
            AppScreenHeader(
                title = type.label(),
                subtitle = stringResource(R.string.stations_type_count, ofType.size),
                leading = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.stations_back),
                        )
                    }
                },
            )
        }
        item(key = "photo") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                GDButton(
                    text = stringResource(R.string.stations_change_photo),
                    onClick = onChangePhoto,
                    style = GDButtonStyle.OUTLINE,
                    icon = Icons.Rounded.PhotoCamera,
                    compact = true,
                    modifier = Modifier.weight(1f),
                )
                if (images.customVersion(type) != null) {
                    GDButton(
                        text = stringResource(R.string.stations_reset_photo),
                        onClick = onResetPhoto,
                        style = GDButtonStyle.OUTLINE,
                        icon = Icons.Rounded.Delete,
                        compact = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        if (ofType.isEmpty()) {
            item(key = "empty") {
                if (!settled) {
                    LoadingState()
                } else {
                    EmptyState(
                        icon = Icons.Rounded.SportsEsports,
                        title = stringResource(R.string.stations_type_empty_title),
                        message = stringResource(R.string.stations_type_empty_message),
                        actionLabel = stringResource(R.string.action_add_station),
                        onAction = onAddStation,
                    )
                }
            }
        } else {
            item(key = "summary") { StationsSummaryCard(summary = summary) }
            item(key = "search") {
                SearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.stations_search_hint),
                )
            }
            item(key = "filters") {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    FilterLabel(stringResource(R.string.stations_filter_status))
                    FilterChips(options = statusOptions, selected = statusFilter, onSelect = { statusFilter = it })
                    FilterLabel(stringResource(R.string.stations_sort_label))
                    ChoiceRow(
                        options = StationSort.entries,
                        selected = sort,
                        label = { stringResource(sortLabelRes(it)) },
                        onSelect = { sort = it },
                    )
                }
            }
            if (shown.isEmpty()) {
                item(key = "no-results") {
                    EmptyState(
                        icon = Icons.Rounded.Search,
                        title = stringResource(R.string.stations_no_results_title),
                        message = stringResource(R.string.stations_no_results_message),
                        actionLabel = stringResource(R.string.stations_clear_filters),
                        onAction = {
                            query = ""
                            statusFilter = StationStatusFilter.ALL
                        },
                    )
                }
            } else {
                items(shown, key = { it.id }) { station ->
                    StationManagementCard(
                        station = station,
                        symbol = symbol,
                        onEdit = { onEdit(station) },
                        onStartSession = if (station.canStartSession()) {
                            { onStart(station) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
