package com.deeper.gamedesk.ui.home

/** The local filter of the station list on the dashboard. */
enum class HomeFilter { ALL, RUNNING, AVAILABLE, PAUSED, MAINTENANCE }

fun HomeFilter.matches(state: CardState): Boolean = when (this) {
    HomeFilter.ALL -> true
    HomeFilter.RUNNING -> state == CardState.RUNNING
    HomeFilter.AVAILABLE -> state == CardState.AVAILABLE
    HomeFilter.PAUSED -> state == CardState.PAUSED
    HomeFilter.MAINTENANCE -> state == CardState.MAINTENANCE
}

/** Live sessions first, then paused ones, then free stations, and broken ones last. */
fun dashboardRank(state: CardState): Int = when (state) {
    CardState.RUNNING -> 0
    CardState.PAUSED -> 1
    CardState.AVAILABLE -> 2
    CardState.MAINTENANCE -> 3
}

/** The cards to show for [selected]: nothing is hidden under "all", and the order is stable. */
fun List<StationCard>.forDashboard(selected: HomeFilter): List<StationCard> =
    filter { selected.matches(it.state) }
        .sortedWith(compareBy({ dashboardRank(it.state) }, { it.station.number }))

fun List<StationCard>.countFor(selected: HomeFilter): Int = count { selected.matches(it.state) }
