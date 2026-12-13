package com.deeper.gamedesk.ui.stations

import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StationTypeLogicTest {

    private fun station(
        id: Long,
        type: StationType,
        status: StationStatus = StationStatus.AVAILABLE,
        session: Long? = null,
        archived: Boolean = false,
    ) = Station(
        id = id,
        number = id.toInt(),
        name = "S$id",
        type = type,
        hourlyRateMinor = 3_000,
        status = status,
        archived = archived,
        activeSessionId = session,
        createdAtWall = 0L,
    )

    // ---- grouping -----------------------------------------------------------------------------

    @Test
    fun onlyTypesWithADeviceGetACard() {
        val stations = listOf(
            station(1, StationType.PC),
            station(2, StationType.PS5),
            station(3, StationType.PS5),
            station(4, StationType.OTHER),
        )
        assertEquals(
            listOf(StationType.PS5, StationType.PC, StationType.OTHER),
            stations.groupedByType().map { it.type },
        )
    }

    @Test
    fun cardsFollowTheDisplayOrder() {
        val stations = StationType.entries.reversed().mapIndexed { index, type -> station(index + 1L, type) }
        assertEquals(
            listOf(StationType.PS5, StationType.PS4, StationType.XBOX, StationType.PC, StationType.PS3, StationType.OTHER),
            stations.groupedByType().map { it.type },
        )
        assertEquals(StationTypeDisplayOrder, stations.groupedByType().map { it.type })
    }

    @Test
    fun aGroupCountsEveryDeviceAndHowTheyStand() {
        val stations = listOf(
            station(1, StationType.PS5),
            station(2, StationType.PS5, session = 10),
            station(3, StationType.PS5, status = StationStatus.MAINTENANCE),
            station(4, StationType.PC),
        )
        val ps5 = stations.groupedByType().first { it.type == StationType.PS5 }
        assertEquals(3, ps5.total)
        assertEquals(1, ps5.available)
        assertEquals(1, ps5.inSession)
        assertEquals(1, ps5.maintenance)
        val pc = stations.groupedByType().first { it.type == StationType.PC }
        assertEquals(1, pc.total)
        assertEquals(1, pc.available)
    }

    @Test
    fun archivedDevicesAreNeverCountedAndAnAllArchivedTypeHasNoCard() {
        val stations = listOf(
            station(1, StationType.PS4, archived = true),
            station(2, StationType.PS5),
            station(3, StationType.PS5, archived = true),
        )
        val groups = stations.groupedByType()
        assertEquals(listOf(StationType.PS5), groups.map { it.type })
        assertEquals(1, groups.single().total)
        assertEquals(listOf(2L), stations.ofType(StationType.PS5).map { it.id })
        assertTrue(stations.ofType(StationType.PS4).isEmpty())
    }

    @Test
    fun noDevicesMeansNoCards() {
        assertTrue(emptyList<Station>().groupedByType().isEmpty())
    }

    // ---- status -------------------------------------------------------------------------------

    @Test
    fun aDeviceIsAvailableInSessionOrInMaintenance() {
        assertEquals(DeviceStatus.AVAILABLE, station(1, StationType.PS5).deviceStatus())
        assertEquals(DeviceStatus.IN_SESSION, station(1, StationType.PS5, session = 5).deviceStatus())
        assertEquals(
            DeviceStatus.MAINTENANCE,
            station(1, StationType.PS5, status = StationStatus.MAINTENANCE).deviceStatus(),
        )
    }

    @Test
    fun anOpenSessionWinsOverMaintenance() {
        val both = station(1, StationType.PS5, status = StationStatus.MAINTENANCE, session = 5)
        assertEquals(DeviceStatus.IN_SESSION, both.deviceStatus())
    }

    @Test
    fun onlyAFreeWorkingDeviceCanStartASession() {
        assertTrue(station(1, StationType.PS5).canStartSession())
        assertFalse(station(1, StationType.PS5, session = 5).canStartSession())
        assertFalse(station(1, StationType.PS5, status = StationStatus.MAINTENANCE).canStartSession())
    }

    // ---- accents and pictures -----------------------------------------------------------------

    @Test
    fun everyTypeHasAnAccentAndTheOwnerFacingOnesAreDistinct() {
        StationType.entries.forEach { assertTrue("$it has no accent", StationTypeAccents.containsKey(it)) }
        assertEquals(TypeAccent.BLUE, StationTypeAccents[StationType.PS5])
        assertEquals(TypeAccent.PURPLE, StationTypeAccents[StationType.PS4])
        assertEquals(TypeAccent.GREEN, StationTypeAccents[StationType.XBOX])
        assertEquals(TypeAccent.TEAL, StationTypeAccents[StationType.PC])
        assertEquals(TypeAccent.NEUTRAL, StationTypeAccents[StationType.PS3])
        assertEquals(TypeAccent.NEUTRAL, StationTypeAccents[StationType.OTHER])
    }

    @Test
    fun onlyTheFourPhotographedTypesHaveABundledPhoto() {
        assertEquals(
            setOf(StationType.PS5, StationType.PS4, StationType.XBOX, StationType.PC),
            BuiltInDeviceImages.keys,
        )
        assertEquals(4, BuiltInDeviceImages.values.toSet().size)
        assertFalse(BuiltInDeviceImages.containsKey(StationType.PS3))
        assertFalse(BuiltInDeviceImages.containsKey(StationType.OTHER))
    }

    @Test
    fun everyTypeHasItsOwnPreferenceKeyAndFile() {
        val keys = StationType.entries.map { DeviceImageStore.prefKey(it) }
        assertEquals(StationType.entries.size, keys.toSet().size)
        assertEquals("device_image_PS5", DeviceImageStore.prefKey(StationType.PS5))
        val files = StationType.entries.map { DeviceImageStore.fileNameFor(it) }
        assertEquals(StationType.entries.size, files.toSet().size)
        assertEquals("ps5.jpg", DeviceImageStore.fileNameFor(StationType.PS5))
        assertNotEquals(DeviceImageStore.prefKey(StationType.PS4), DeviceImageStore.prefKey(StationType.PS5))
    }
}
