package com.deeper.gamedesk.ui.stations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.ui.common.AppScreenHeader
import com.deeper.gamedesk.ui.common.CenteredContent
import com.deeper.gamedesk.ui.common.ChipOption
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.FilterChips
import com.deeper.gamedesk.ui.common.LoadingState
import com.deeper.gamedesk.ui.common.SearchField
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.Spacing
import kotlinx.coroutines.delay

private sealed interface EditTarget {
    data object New : EditTarget

    data class Existing(val station: Station) : EditTarget
}

private fun sortLabelRes(sort: StationSort): Int = when (sort) {
    StationSort.NUMBER -> R.string.stations_sort_number
    StationSort.NAME -> R.string.stations_sort_name
    StationSort.PRICE -> R.string.stations_sort_price
}

/**
 * Device management: the active stations with search, status and console-type filters and a sort
 * order, a card per station with a clear edit button, and the add / edit / archive flows. It shows
 * only stored facts about the stations; live session figures belong to the Home screen.
 */
@Composable
fun StationsScreen(viewModel: StationsViewModel = appViewModel { StationsViewModel(it) }) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var editing by remember { mutableStateOf<EditTarget?>(null) }
    // A failed save is explained inside the open form, where the person is looking; a message
    // that arrives with no form open goes to the snackbar as before.
    var saveError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect {
            val text = context.getString(it.resId)
            if (editing != null) saveError = text else snackbar.showSnackbar(text)
        }
    }
    val symbol = state.currencySymbol.ifBlank { stringResource(R.string.default_currency_symbol) }

    var query by rememberSaveable { mutableStateOf("") }
    var statusFilter by rememberSaveable { mutableStateOf(StationStatusFilter.ALL) }
    var typeFilter by rememberSaveable { mutableStateOf<StationType?>(null) }
    var sort by rememberSaveable { mutableStateOf(StationSort.NUMBER) }

    // The list comes from the local database in a blink, but the first emission is an empty
    // placeholder: until a moment has passed an empty list shows a loading state.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(700)
        settled = true
    }

    val shown = remember(state.stations, query, statusFilter, typeFilter, sort) {
        state.stations.forManagement(query, statusFilter, typeFilter, sort)
    }
    val summary = remember(state.stations) { state.stations.summary() }
    val typesPresent = remember(state.stations) {
        StationType.entries.filter { type -> state.stations.any { it.type == type } }
    }

    val allLabel = stringResource(R.string.home_filter_all)
    val statusOptions = listOf(
        ChipOption(StationStatusFilter.ALL, allLabel, state.stations.size),
        ChipOption(StationStatusFilter.AVAILABLE, stringResource(R.string.state_available), state.stations.count { StationStatusFilter.AVAILABLE.matches(it) }),
        ChipOption(StationStatusFilter.MAINTENANCE, stringResource(R.string.state_maintenance), state.stations.count { StationStatusFilter.MAINTENANCE.matches(it) }),
    )
    val typeOptions = buildList<ChipOption<StationType?>> {
        add(ChipOption(null, stringResource(R.string.stations_type_all_label), state.stations.size))
        typesPresent.forEach { type ->
            add(ChipOption(type, type.label(), state.stations.count { it.type == type }))
        }
    }

    fun openForm(target: EditTarget) {
        saveError = null
        editing = target
    }

    CenteredContent {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            // Room under the last card for the add button and the bottom bar.
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            item(key = "header") {
                AppScreenHeader(
                    title = stringResource(R.string.nav_stations),
                    subtitle = stringResource(R.string.stations_active_count, state.stations.size),
                )
            }
            if (state.stations.isEmpty()) {
                item(key = "empty") {
                    if (!settled) {
                        LoadingState()
                    } else {
                        EmptyState(
                            icon = Icons.Rounded.SportsEsports,
                            title = stringResource(R.string.stations_empty_title),
                            message = stringResource(R.string.stations_empty_message),
                            actionLabel = stringResource(R.string.action_add_station),
                            onAction = { openForm(EditTarget.New) },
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
                        if (typesPresent.size > 1) {
                            FilterLabel(stringResource(R.string.stations_filter_type))
                            FilterChips(options = typeOptions, selected = typeFilter, onSelect = { typeFilter = it })
                        }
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
                                typeFilter = null
                            },
                        )
                    }
                } else {
                    items(shown, key = { it.id }) { station ->
                        StationManagementCard(
                            station = station,
                            symbol = symbol,
                            onEdit = { openForm(EditTarget.Existing(station)) },
                        )
                    }
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { openForm(EditTarget.New) },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(Spacing.lg),
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
            text = { Text(stringResource(R.string.action_add_station)) },
        )
        SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
    }

    when (val target = editing) {
        null -> Unit
        is EditTarget.New -> StationEditDialog(
            station = null,
            suggestedNumber = (state.stations.maxOfOrNull { it.number } ?: 0) + 1,
            defaultHourlyRate = state.defaultHourlyRateMinor?.let { Money(it) },
            onSave = { draft ->
                saveError = null
                viewModel.add(draft) { editing = null }
            },
            onArchive = null,
            onDismiss = { editing = null },
            symbol = symbol,
            errorMessage = saveError,
        )
        is EditTarget.Existing -> StationEditDialog(
            station = target.station,
            suggestedNumber = target.station.number,
            onSave = { draft ->
                saveError = null
                viewModel.update(target.station.id, draft) { editing = null }
            },
            onArchive = {
                saveError = null
                viewModel.archive(target.station.id) { editing = null }
            },
            onDismiss = { editing = null },
            symbol = symbol,
            errorMessage = saveError,
        )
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
