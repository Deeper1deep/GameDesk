package com.deeper.gamedesk.ui.stations

import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.ui.common.ActionViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * Starts a session from a device's card on the Devices tab. It adds no rule of its own: it calls the
 * same SessionRepository.start() the Home screen calls, with the same arguments, and the repository
 * decides (a busy station, a station in maintenance, a mirror device). A refusal is shown as a
 * message; success needs none, because the card turns to "session in progress" at once.
 */
class StationSessionViewModel(private val container: AppContainer) : ActionViewModel() {

    val customers: StateFlow<List<Customer>> = container.customers.observeActive()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** [plannedMinutes] null means an open-ended session; [customerId] null is a walk-in. */
    fun start(stationId: Long, customerId: Long?, customerName: String, plannedMinutes: Int?) = guarded {
        val plannedMillis = plannedMinutes?.let { it * MILLIS_PER_MINUTE }
        handle(container.sessions.start(stationId, customerName, plannedMillis, customerId))
    }

    private companion object {
        const val MILLIS_PER_MINUTE = 60_000L
    }
}
