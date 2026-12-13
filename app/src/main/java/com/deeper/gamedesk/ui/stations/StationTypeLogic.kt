package com.deeper.gamedesk.ui.stations

import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType

/** The order the type cards appear in on the Devices tab. */
val StationTypeDisplayOrder: List<StationType> = listOf(
    StationType.PS5,
    StationType.PS4,
    StationType.XBOX,
    StationType.PC,
    StationType.PS3,
    StationType.OTHER,
)

/** What one device is doing right now, from stored facts only. */
enum class DeviceStatus { AVAILABLE, IN_SESSION, MAINTENANCE }

/** An open session always wins: a station with one can not be in maintenance at the same time. */
fun Station.deviceStatus(): DeviceStatus = when {
    activeSessionId != null -> DeviceStatus.IN_SESSION
    status == StationStatus.MAINTENANCE -> DeviceStatus.MAINTENANCE
    else -> DeviceStatus.AVAILABLE
}

/** Only a free, working station offers "start a session". The repository checks it again. */
fun Station.canStartSession(): Boolean = deviceStatus() == DeviceStatus.AVAILABLE

/** One type card: how many active devices of the type, and how they stand. */
data class StationTypeGroup(
    val type: StationType,
    val total: Int,
    val available: Int,
    val inSession: Int,
    val maintenance: Int,
)

/**
 * The type cards to show: one for each type that has at least one device that is not archived,
 * in [StationTypeDisplayOrder]. A type without devices gets no card.
 */
fun List<Station>.groupedByType(): List<StationTypeGroup> {
    val live = filter { !it.archived }
    return StationTypeDisplayOrder.mapNotNull { type ->
        val ofType = live.filter { it.type == type }
        if (ofType.isEmpty()) {
            null
        } else {
            StationTypeGroup(
                type = type,
                total = ofType.size,
                available = ofType.count { it.deviceStatus() == DeviceStatus.AVAILABLE },
                inSession = ofType.count { it.deviceStatus() == DeviceStatus.IN_SESSION },
                maintenance = ofType.count { it.deviceStatus() == DeviceStatus.MAINTENANCE },
            )
        }
    }
}

fun List<Station>.ofType(type: StationType): List<Station> = filter { it.type == type && !it.archived }

/** The accent colour family of a type card. The theme turns each into a real colour. */
enum class TypeAccent { BLUE, PURPLE, GREEN, TEAL, NEUTRAL }

val StationTypeAccents: Map<StationType, TypeAccent> = mapOf(
    StationType.PS5 to TypeAccent.BLUE,
    StationType.PS4 to TypeAccent.PURPLE,
    StationType.XBOX to TypeAccent.GREEN,
    StationType.PC to TypeAccent.TEAL,
    StationType.PS3 to TypeAccent.NEUTRAL,
    StationType.OTHER to TypeAccent.NEUTRAL,
)
