package com.deeper.gamedesk.ui.suppliers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.SupplierRow
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.SupplierDraft
import com.deeper.gamedesk.ui.common.UiMessage
import com.deeper.gamedesk.ui.common.messageRes
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SupplierListUiState(
    val rows: List<SupplierRow> = emptyList(),
    val query: String = "",
    val showArchived: Boolean = false,
)

/** The suppliers list: search, archived toggle, add/edit/archive, one balance per row. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SupplierListViewModel(container: AppContainer) : ViewModel() {
    private val repo = container.suppliers

    private val query = MutableStateFlow("")
    private val showArchived = MutableStateFlow(false)
    private val busy = MutableStateFlow(false)
    private val messages = Channel<UiMessage>(Channel.BUFFERED)

    val messagesFlow: Flow<UiMessage> = messages.receiveAsFlow()
    val isBusy: StateFlow<Boolean> = busy

    val uiState: StateFlow<SupplierListUiState> =
        combine(query, showArchived) { q, archived -> q to archived }
            .flatMapLatest { (q, archived) ->
                repo.searchWithBalance(q, archived)
                    .map { rows -> SupplierListUiState(rows, q, archived) }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SupplierListUiState())

    fun setQuery(value: String) {
        query.value = value
    }

    fun toggleArchived() {
        showArchived.value = !showArchived.value
    }

    fun add(draft: SupplierDraft, onDone: () -> Unit) {
        guarded {
            handle(repo.add(draft)) { onDone() }
        }
    }

    fun archive(id: Long, onDone: () -> Unit) {
        guarded {
            handle(repo.archive(id)) { onDone() }
        }
    }

    private fun guarded(block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                busy.value = false
            }
        }
    }

    private suspend fun handle(outcome: Outcome<*>, onSuccess: (() -> Unit)? = null) {
        when (outcome) {
            is Outcome.Ok -> onSuccess?.invoke()
            is Outcome.Fail -> messages.send(UiMessage(outcome.reason.messageRes()))
        }
    }
}
