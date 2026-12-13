package com.deeper.gamedesk.ui.stations

import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StationsLogicTest {

    private fun station(
        id: Long,
        number: Int,
        name: String,
        type: StationType = StationType.PS5,
        rate: Long = 3_000,
        status: StationStatus = StationStatus.AVAILABLE,
        activeSessionId: Long? = null,
    ) = Station(
        id = id,
        number = number,
        name = name,
        type = type,
        hourlyRateMinor = rate,
        status = status,
        activeSessionId = activeSessionId,
        createdAtWall = 0L,
    )

    private val stations = listOf(
        station(1, 3, "Zed Room", StationType.PC, rate = 2_000),
        station(2, 1, "Alpha", StationType.PS5, rate = 5_000, activeSessionId = 10),
        station(3, 2, "Beta", StationType.PS4, rate = 3_000, status = StationStatus.MAINTENANCE),
        station(4, 12, "Gamma", StationType.PS5, rate = 4_000),
    )

    private fun ids(list: List<Station>) = list.map { it.id }

    @Test
    fun defaultOrderIsByNumber() {
        val shown = stations.forManagement("", StationStatusFilter.ALL, null, StationSort.NUMBER)
        assertEquals(listOf(2L, 3L, 1L, 4L), ids(shown))
    }

    @Test
    fun sortsByNameAndByPrice() {
        assertEquals(
            listOf(2L, 3L, 4L, 1L),
            ids(stations.forManagement("", StationStatusFilter.ALL, null, StationSort.NAME)),
        )
        assertEquals(
            listOf(1L, 3L, 4L, 2L),
            ids(stations.forManagement("", StationStatusFilter.ALL, null, StationSort.PRICE)),
        )
    }

    @Test
    fun searchMatchesNameIgnoringCaseAndNumber() {
        assertEquals(listOf(1L), ids(stations.forManagement("zed", StationStatusFilter.ALL, null, StationSort.NUMBER)))
        assertEquals(listOf(4L), ids(stations.forManagement("12", StationStatusFilter.ALL, null, StationSort.NUMBER)))
        assertEquals(listOf(2L), ids(stations.forManagement("  alp ", StationStatusFilter.ALL, null, StationSort.NUMBER)))
        assertTrue(stations.forManagement("nothing", StationStatusFilter.ALL, null, StationSort.NUMBER).isEmpty())
    }

    @Test
    fun statusAndTypeFiltersCombine() {
        assertEquals(
            listOf(3L),
            ids(stations.forManagement("", StationStatusFilter.MAINTENANCE, null, StationSort.NUMBER)),
        )
        assertEquals(
            listOf(2L, 4L),
            ids(stations.forManagement("", StationStatusFilter.AVAILABLE, StationType.PS5, StationSort.NUMBER)),
        )
        assertTrue(
            stations.forManagement("", StationStatusFilter.MAINTENANCE, StationType.PC, StationSort.NUMBER).isEmpty(),
        )
    }

    @Test
    fun summaryCountsOnlyStoredFacts() {
        val summary = stations.summary()
        assertEquals(4, summary.total)
        assertEquals(1, summary.withSession)
        assertEquals(1, summary.maintenance)
        // Station 2 is in working order but has a session, so it is not counted as free.
        assertEquals(2, summary.available)
    }

    @Test
    fun validFormHasNoErrors() {
        val errors = validateStationForm("4", "Room", "50", "")
        assertFalse(errors.any)
        assertFalse(validateStationForm(" 4 ", "Room", "50", "20").any)
    }

    @Test
    fun eachBadFieldIsReportedOnItsOwn() {
        assertTrue(validateStationForm("0", "Room", "50", "").number)
        assertTrue(validateStationForm("-3", "Room", "50", "").number)
        assertTrue(validateStationForm("x", "Room", "50", "").number)
        assertTrue(validateStationForm("4", "  ", "50", "").name)
        assertTrue(validateStationForm("4", "Room", "", "").rate)
        assertTrue(validateStationForm("4", "Room", "0", "").rate)
        assertTrue(validateStationForm("4", "Room", "abc", "").rate)
        assertTrue(validateStationForm("4", "Room", "50", "abc").minimumCharge)
        assertFalse(validateStationForm("4", "Room", "50", "").minimumCharge)
    }
}
