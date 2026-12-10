package com.deeper.gamedesk.ui.reports

import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.DailyClosing
import com.deeper.gamedesk.data.db.DebtRow
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.ProductSold
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.StationPerformance
import com.deeper.gamedesk.data.db.enabledMethods
import com.deeper.gamedesk.data.repo.PeriodReport
import com.deeper.gamedesk.ui.common.ActionViewModel
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

data class ReportsUiState(
    val loaded: Boolean = false,
    val selection: PeriodSelection? = null,
    val today: LocalDate = LocalDate.of(1970, 1, 1),
    val report: PeriodReport? = null,
    val stations: List<StationPerformance> = emptyList(),
    val topProducts: List<ProductSold> = emptyList(),
    /** Everything still owed to the shop, whatever the selected period. */
    val debts: List<DebtRow> = emptyList(),
    /** The closing of the selected day, when a single day is selected and it is closed. */
    val closingOfDay: DailyClosing? = null,
    val closings: List<DailyClosing> = emptyList(),
    val currencySymbol: String = "",
    /** Payment methods the debt-payment dialog may offer, from settings. */
    val paymentMethods: List<PaymentMethod> = PaymentMethod.entries,
)

class ReportsViewModel(private val container: AppContainer) : ActionViewModel() {

    private fun zone(): ZoneId = ZoneId.systemDefault()

    private fun today(): LocalDate = BusinessDay.dateOf(container.time.wallMillis(), zone())

    private val selection = MutableStateFlow(PeriodSelection(PeriodMode.DAY, today()))

    // Bumped after a payment or a closing so the screen refreshes at once.
    private val reload = MutableStateFlow(0)

    // Re-checks the date once a minute so the report rolls over at midnight while the screen
    // is open. In-memory only: it emits only when the date actually changes, no database work.
    // Mirrors ExpensesViewModel.
    private val dateTick: Flow<LocalDate> = flow {
        while (true) {
            emit(Unit)
            delay(60_000)
        }
    }.map { today() }.distinctUntilChanged()

    // Either trigger re-reads the report: a data change, or a new day. (combine() only has
    // typed overloads up to 5 flows, so the two triggers are merged into one flow first.)
    private val refresh: Flow<Unit> = merge(
        container.reports.observeChanges(),
        dateTick.map { },
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<ReportsUiState> = combine(
        selection,
        reload,
        // The report is read with queries, so it is re-read whenever the data it reads
        // changes (a session, sale, payment, expense or item write) and immediately after
        // any action done here — instead of every 5 seconds while the screen is visible.
        refresh,
        container.settings.observe(),
        container.closings.observeAll(),
    ) { sel, _, _, settings, closings -> Triple(sel, settings, closings) }
        .mapLatest { (sel, settings, closings) -> load(sel, settings, closings) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReportsUiState())

    private suspend fun load(
        sel: PeriodSelection,
        settings: ShopSettings,
        closings: List<DailyClosing>,
    ): ReportsUiState {
        val (from, to) = sel.range(zone())
        return ReportsUiState(
            loaded = true,
            selection = sel,
            today = today(),
            report = container.reports.report(from, to),
            stations = container.reports.stationPerformance(from, to),
            topProducts = container.reports.topProducts(from, to),
            debts = container.reports.debts(),
            closingOfDay = if (sel.mode == PeriodMode.DAY) {
                closings.firstOrNull { it.businessDate == sel.anchor.toString() }
            } else {
                null
            },
            closings = closings,
            currencySymbol = settings.currencySymbol,
            paymentMethods = settings.enabledMethods(),
        )
    }

    fun setMode(mode: PeriodMode) {
        selection.update { it.copy(mode = mode) }
    }

    fun shift(direction: Int) {
        selection.update { it.shifted(direction, today()) }
    }

    fun setCustomRange(start: LocalDate, end: LocalDate) {
        selection.update { it.withCustomRange(start, end) }
    }

    /** Collects (part of) an old debt, whether it is a finished session or a sale. */
    fun payDebt(
        debt: DebtRow,
        amount: Money,
        method: PaymentMethod,
        reference: String,
        idempotencyKey: String,
        onDone: () -> Unit,
    ) = guarded {
        val outcome = if (debt.kind == KIND_SESSION) {
            container.payments.paySession(debt.id, amount, method, reference, idempotencyKey)
        } else {
            container.sales.paySale(debt.id, amount, method, reference, idempotencyKey)
        }
        handle(outcome) {
            reload.update { it + 1 }
            onDone()
        }
    }

    /** Closes the selected day with the cash the owner counted in the drawer. */
    fun closeDay(actualCash: Money, note: String, onDone: () -> Unit) = guarded {
        val date = selection.value.anchor
        handle(container.closings.close(date, zone(), actualCash, note.ifBlank { null })) {
            reload.update { it + 1 }
            onDone()
        }
    }

    /** Reopens the selected (closed) day so it can be corrected and closed again. */
    fun reopenDay(date: LocalDate, onDone: () -> Unit) = guarded {
        handle(container.closings.reopen(date)) {
            reload.update { it + 1 }
            onDone()
        }
    }

    private companion object {
        const val KIND_SESSION = "SESSION"
    }
}
