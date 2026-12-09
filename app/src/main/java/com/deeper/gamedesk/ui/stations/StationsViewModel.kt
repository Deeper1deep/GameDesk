package com.deeper.gamedesk.ui.stations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.ui.common.UiMessage
import com.deeper.gamedesk.ui.common.messageRes
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class StationsUiState(
    val stations: List<Station> = emptyList(),
    val currencySymbol: String = "",
    /** Prefills the hourly rate field of a newly added station. */
    val defaultHourlyRateMinor: Long? = null,
)

class StationsViewModel(private val container: AppContainer) : ViewModel() {

    val state: StateFlow<StationsUiState> = combine(
        container.stations.observeActive(),
        container.settings.observe(),
    ) { stations, settings ->
        StationsUiState(stations, settings.currencySymbol, settings.defaultHourlyRateMinor)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StationsUiState())


    private val messageChannel = Channel<UiMessage>(Channel.BUFFERED)
    val messages: Flow<UiMessage> = messageChannel.receiveAsFlow()

    private var busy = false

    private fun guarded(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    /** Reports the outcome and calls [onOk] only when the change was really saved. */
    private suspend fun handle(outcome: Outcome<*>, onOk: () -> Unit) {
        when (outcome) {
            is Outcome.Ok -> onOk()
            is Outcome.Fail -> messageChannel.send(UiMessage(outcome.reason.messageRes()))
        }
    }

    fun add(draft: StationDraft, onSaved: () -> Unit) = guarded {
        handle(container.stations.add(draft), onSaved)
    }

    fun update(id: Long, draft: StationDraft, onSaved: () -> Unit) = guarded {
        handle(container.stations.update(id, draft), onSaved)

    }

    fun archive(id: Long, onDone: () -> Unit) = guarded {
        handle(container.stations.archive(id), onDone)
    }
}
