package com.deeper.gamedesk.ui.expenses

import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.db.Expense
import com.deeper.gamedesk.data.repo.ExpenseDraft
import com.deeper.gamedesk.ui.common.ActionViewModel
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

data class ExpensesUiState(
    val expenses: List<Expense> = emptyList(),
    val totalMinor: Long = 0L,
    val currencySymbol: String = "",
    /** Presentation gate; ExpenseRepository enforces RECORD_EXPENSE. */
    val canRecord: Boolean = true,
)

/** Today's expenses. Older days are read in the reports. */
class ExpensesViewModel(private val container: AppContainer) : ActionViewModel() {

    private data class DayRange(val from: Long, val to: Long)

    // Re-checks the date once a minute so the list rolls over at midnight while the screen is open.
    private val today: Flow<DayRange> = flow {
        while (true) {
            emit(Unit)
            delay(60_000)
        }
    }.map {
        val zone = ZoneId.systemDefault()
        val date = BusinessDay.dateOf(container.time.wallMillis(), zone)
        DayRange(BusinessDay.startOf(date, zone), BusinessDay.endExclusiveOf(date, zone))
    }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val baseState: Flow<ExpensesUiState> = today.flatMapLatest { range ->
        combine(
            container.expenses.observeBetween(range.from, range.to),
            container.expenses.observeTotalBetween(range.from, range.to),
            container.settings.observe(),
        ) { expenses, total, settings ->
            ExpensesUiState(expenses, total, settings.currencySymbol)
        }
    }

    val state: StateFlow<ExpensesUiState> =
        combine(baseState, container.auth.state) { loaded, auth ->
            loaded.copy(canRecord = auth.can(AppPermission.RECORD_EXPENSE))
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ExpensesUiState())

    fun add(draft: ExpenseDraft, onSaved: () -> Unit) = guarded {
        handle(container.expenses.add(draft), onSaved)
    }

    fun update(id: Long, draft: ExpenseDraft, onSaved: () -> Unit) = guarded {
        handle(container.expenses.update(id, draft), onSaved)
    }

    fun void(id: Long, onDone: () -> Unit) = guarded {
        handle(container.expenses.void(id), onDone)
    }
}
