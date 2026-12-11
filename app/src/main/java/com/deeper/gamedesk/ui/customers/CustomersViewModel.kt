package com.deeper.gamedesk.ui.customers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.data.repo.CustomerDraft
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.ui.common.UiMessage
import com.deeper.gamedesk.ui.common.messageRes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CustomersUiState(
    val customers: List<Customer> = emptyList(),
    val query: String = "",
)

class CustomersViewModel(private val container: AppContainer) : ViewModel() {

    private val query = MutableStateFlow("")

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<CustomersUiState> = query
        .flatMapLatest { q ->
            // An empty query matches every active customer (the DAO search is a
            // plain substring match), so one flow serves the list and the search.
            container.customers.search(q).map { CustomersUiState(it, q) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CustomersUiState())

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

    fun setQuery(text: String) {
        query.value = text
    }

    fun add(draft: CustomerDraft, onSaved: () -> Unit) = guarded {
        handle(container.customers.add(draft), onSaved)
    }

    fun update(id: Long, draft: CustomerDraft, onSaved: () -> Unit) = guarded {
        handle(container.customers.update(id, draft), onSaved)
    }

    fun archive(id: Long, onDone: () -> Unit) = guarded {
        handle(container.customers.archive(id), onDone)
    }
}
