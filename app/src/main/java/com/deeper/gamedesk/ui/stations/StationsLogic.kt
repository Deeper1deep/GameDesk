package com.deeper.gamedesk.ui.stations

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType

/** Which stations the management list shows, by their stored status. */
enum class StationStatusFilter { ALL, AVAILABLE, MAINTENANCE }

enum class StationSort { NUMBER, NAME, PRICE }

fun StationStatusFilter.matches(station: Station): Boolean = when (this) {
    StationStatusFilter.ALL -> true
    StationStatusFilter.AVAILABLE -> station.status == StationStatus.AVAILABLE
    StationStatusFilter.MAINTENANCE -> station.status == StationStatus.MAINTENANCE
}

private fun StationSort.comparator(): Comparator<Station> = when (this) {
    StationSort.NUMBER -> compareBy<Station> { it.number }.thenBy { it.id }
    StationSort.NAME -> compareBy<Station> { it.name.lowercase() }.thenBy { it.number }
    StationSort.PRICE -> compareBy<Station> { it.hourlyRateMinor }.thenBy { it.number }
}

/**
 * The stations to list: those matching the search text (in the name or the number), the status
 * and the console type, in the chosen order. Nothing is ever removed from the data, only hidden.
 */
fun List<Station>.forManagement(
    query: String,
    status: StationStatusFilter,
    type: StationType?,
    sort: StationSort,
): List<Station> {
    val text = query.trim()
    return filter { station ->
        status.matches(station) &&
            (type == null || station.type == type) &&
            (text.isEmpty() || station.name.contains(text, ignoreCase = true) || station.number.toString().contains(text))
    }.sortedWith(sort.comparator())
}

/** How the active stations stand. Built only from stored data: nothing here is a guess. */
data class StationsSummary(
    val total: Int,
    /** In working order and with no open session. */
    val available: Int,
    val maintenance: Int,
    /** Stations that have an open (running or paused) session right now. */
    val withSession: Int,
)

fun List<Station>.summary(): StationsSummary = StationsSummary(
    total = size,
    available = count { it.status == StationStatus.AVAILABLE && it.activeSessionId == null },
    maintenance = count { it.status == StationStatus.MAINTENANCE },
    withSession = count { it.activeSessionId != null },
)

/** Which fields of the station form are not acceptable yet. */
data class StationFormErrors(
    val number: Boolean,
    val name: Boolean,
    val rate: Boolean,
    val minimumCharge: Boolean,
) {
    val any: Boolean get() = number || name || rate || minimumCharge
}

/**
 * The rules of the station form: a positive whole number, a name, a hourly price in whole pounds
 * above zero, and a minimum charge that is either empty ("use the shop default") or a whole number.
 */
fun validateStationForm(
    numberText: String,
    name: String,
    rateText: String,
    minimumText: String,
): StationFormErrors {
    val number = numberText.trim().toIntOrNull()
    val rate = Money.parseWholeMajor(rateText)
    val minimumInvalid = minimumText.isNotBlank() && Money.parseWholeMajor(minimumText) == null
    return StationFormErrors(
        number = number == null || number <= 0,
        name = name.isBlank(),
        rate = rate == null || !rate.isPositive,
        minimumCharge = minimumInvalid,
    )
}
