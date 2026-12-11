package com.deeper.gamedesk.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeFiltersTest {

    @Test
    fun allShowsEveryState() {
        CardState.entries.forEach { assertTrue(HomeFilter.ALL.matches(it)) }
    }

    @Test
    fun eachSpecificFilterShowsOnlyItsOwnState() {
        val pairs = mapOf(
            HomeFilter.RUNNING to CardState.RUNNING,
            HomeFilter.AVAILABLE to CardState.AVAILABLE,
            HomeFilter.PAUSED to CardState.PAUSED,
            HomeFilter.MAINTENANCE to CardState.MAINTENANCE,
        )
        pairs.forEach { (filter, own) ->
            CardState.entries.forEach { state ->
                assertEquals("$filter vs $state", state == own, filter.matches(state))
            }
        }
    }

    @Test
    fun everyStateBelongsToExactlyOneSpecificFilter() {
        val specific = HomeFilter.entries.filter { it != HomeFilter.ALL }
        CardState.entries.forEach { state ->
            assertEquals(1, specific.count { it.matches(state) })
        }
        assertFalse(specific.isEmpty())
    }

    @Test
    fun liveSessionsComeFirstAndBrokenStationsLast() {
        val ordered = CardState.entries.sortedBy { dashboardRank(it) }
        assertEquals(
            listOf(CardState.RUNNING, CardState.PAUSED, CardState.AVAILABLE, CardState.MAINTENANCE),
            ordered,
        )
    }

    @Test
    fun ranksAreDistinctSoTheOrderIsStable() {
        assertEquals(CardState.entries.size, CardState.entries.map { dashboardRank(it) }.toSet().size)
    }
}
