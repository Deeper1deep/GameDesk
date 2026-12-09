package com.deeper.gamedesk.ui.stations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight

import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.StatusPill
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

private sealed interface EditTarget {
    data object New : EditTarget

    data class Existing(val station: Station) : EditTarget
}

@Composable
fun StationsScreen(viewModel: StationsViewModel = appViewModel { StationsViewModel(it) }) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }
    var editing by remember { mutableStateOf<EditTarget?>(null) }
    val symbol = state.currencySymbol.ifBlank { stringResource(R.string.default_currency_symbol) }

    Box(modifier = Modifier.fillMaxSize()) {

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            if (state.stations.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.stations_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            items(state.stations, key = { it.id }) { station ->
                StationRow(station, symbol, onEdit = { editing = EditTarget.Existing(station) })
            }
        }
        ExtendedFloatingActionButton(
            onClick = { editing = EditTarget.New },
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
            onSave = { draft -> viewModel.add(draft) { editing = null } },
            onArchive = null,
            onDismiss = { editing = null },
        )
        is EditTarget.Existing -> StationEditDialog(
            station = target.station,
            suggestedNumber = target.station.number,
            onSave = { draft -> viewModel.update(target.station.id, draft) { editing = null } },
            onArchive = { viewModel.archive(target.station.id) { editing = null } },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun StationRow(station: Station, symbol: String, onEdit: () -> Unit) {
    val tokens = GameDeskTokens.colors
    GDCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = station.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.station_number_and_type, station.number, station.type.label()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = stringResource(
                        R.string.label_rate_per_hour,
                        Formatting.moneyWithSymbol(Money(station.hourlyRateMinor), symbol),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (station.status == StationStatus.MAINTENANCE) {
                StatusPill(stringResource(R.string.state_maintenance), tokens.danger)
            }
            TextButton(onClick = onEdit) { Text(stringResource(R.string.action_edit)) }
        }
    }
}
