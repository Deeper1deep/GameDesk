package com.deeper.gamedesk.ui.stations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.ui.common.AppScreenHeader
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.LoadingState
import com.deeper.gamedesk.ui.theme.Spacing

// A type card is never narrower than this: one per row on a phone, more on a tablet.
private val TypeCardMinWidth = Spacing.xxl * 8

// Room under the last card for the add button and the bottom navigation bar.
private val BottomClearance = Spacing.xxl * 3

/** The Devices tab's front page: one card per device type that has at least one active device. */
@Composable
internal fun StationTypesContent(
    stations: List<Station>,
    settled: Boolean,
    images: DeviceImages,
    onOpenType: (StationType) -> Unit,
    onChangePhoto: (StationType) -> Unit,
    onResetPhoto: (StationType) -> Unit,
    onAddStation: () -> Unit,
) {
    val groups = remember(stations) { stations.groupedByType() }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = TypeCardMinWidth),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = Spacing.lg,
            end = Spacing.lg,
            top = Spacing.lg,
            bottom = BottomClearance,
        ),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
            AppScreenHeader(
                title = stringResource(R.string.nav_stations),
                subtitle = stringResource(R.string.stations_active_count, stations.size),
            )
        }
        // A full-width button under the header: the app's overflow menu owns the
        // end of the header line, so nothing else is placed there.
        if (groups.isNotEmpty()) {
            item(key = "add", span = { GridItemSpan(maxLineSpan) }) {
                GDButton(
                    text = stringResource(R.string.action_add_station),
                    onClick = onAddStation,
                    icon = Icons.Rounded.Add,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (groups.isEmpty()) {
            item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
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
        } else {
            items(groups, key = { it.type.name }) { group ->
                StationTypeCard(
                    group = group,
                    images = images,
                    onOpen = { onOpenType(group.type) },
                    onChangePhoto = { onChangePhoto(group.type) },
                    onResetPhoto = { onResetPhoto(group.type) },
                )
            }
        }
    }
}
