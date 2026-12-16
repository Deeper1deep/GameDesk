package com.deeper.gamedesk.ui.reports

import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.db.DailyClosing
import com.deeper.gamedesk.data.db.DebtRow
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.ProductSold
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.StationPerformance
import com.deeper.gamedesk.data.db.enabledMethods
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PeriodReport
import com.deeper.gamedesk.receipt.ReceiptModel
import com.deeper.gamedesk.ui.common.ActionViewModel
import com.deeper.gamedesk.ui.common.Formatting
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/** Sales of one day of a multi-day period. */
data class DayTotal(val date: LocalDate, val minor: Long)

data class ReportsUiState(
    val loaded: Boolean = false,
    val selection: PeriodSelection? = null,
    val today: LocalDate = LocalDate.of(1970, 1, 1),
    val report: PeriodReport? = null,
    /** Day-by-day sales for periods of 2 to 31 days; empty otherwise. */
    val daily: List<DayTotal> = emptyList(),
    val stations: List<StationPerformance> = emptyList(),
    val topProducts: List<ProductSold> = emptyList(),
    /** Everything still owed to the shop, whatever the selected period. */
    val debts: List<DebtRow> = emptyList(),
    /** The closing of the selected day, when a single day is selected and it is closed. */
    val closingOfDay: DailyClosing? = null,
    /** The float recorded for the selected day, or null when it was not recorded. */
    val openingCashMinor: Long? = null,
    val closings: List<DailyClosing> = emptyList(),
    val currencySymbol: String = "",
    /** Shop name from settings; blank means the screen should use the app name. */
    val shopName: String = "",
    /** Shop logo URI from settings, or null when none was chosen. */
    val logoUri: String? = null,
    /** Payment methods the debt-payment dialog may offer, from settings. */
    val paymentMethods: List<PaymentMethod> = PaymentMethod.entries,
    /** Presentation gate for the closing actions; the repository enforces DAY_CLOSING. */
    val canCloseDay: Boolean = true,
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
    private val baseState: Flow<ReportsUiState> = combine(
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

    val state: StateFlow<ReportsUiState> = combine(baseState, container.auth.state) { loaded, auth ->
        loaded.copy(canCloseDay = auth.can(AppPermission.DAY_CLOSING))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReportsUiState())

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
            // Without VIEW_REPORTS the tab is hidden and these reads refuse;
            // the empty state is only a fallback, never fabricated figures.
            report = (container.reports.report(from, to) as? Outcome.Ok)?.value,
            daily = dailyTotals(sel),
            stations = (container.reports.stationPerformance(from, to) as? Outcome.Ok)?.value
                ?: emptyList(),
            topProducts = (container.reports.topProducts(from, to) as? Outcome.Ok)?.value
                ?: emptyList(),
            debts = (container.reports.debts() as? Outcome.Ok)?.value ?: emptyList(),
            closingOfDay = if (sel.mode == PeriodMode.DAY) {
                closings.firstOrNull { it.businessDate == sel.anchor.toString() }
            } else {
                null
            },
            openingCashMinor = if (sel.mode == PeriodMode.DAY) {
                container.dayOpenings.get(sel.anchor)?.openingCashMinor
            } else {
                null
            },
            closings = closings,
            currencySymbol = settings.currencySymbol,
            shopName = settings.shopName,
            logoUri = settings.logoUri,
            paymentMethods = settings.enabledMethods(),
        )
    }

    /** Same figure as "total sales", one day at a time. Days that have not started are left out. */
    private suspend fun dailyTotals(sel: PeriodSelection): List<DayTotal> {
        val last = if (sel.endDate.isAfter(today())) today() else sel.endDate
        val days = generateSequence(sel.startDate) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.take(32).toList()
        if (days.size !in 2..31) return emptyList()
        return days.map { day ->
            val from = BusinessDay.startOf(day, zone())
            val to = BusinessDay.endExclusiveOf(day, zone())
            val report = (container.reports.report(from, to) as? Outcome.Ok)?.value
            DayTotal(day, report?.totalSales?.minor ?: 0L)
        }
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

    /** The receipt of one debt (a finished session or a sale), shown until dismissed. */
    private val _receipt = MutableStateFlow<ReceiptModel?>(null)
    val receipt: StateFlow<ReceiptModel?> = _receipt.asStateFlow()

    /**
     * Loads the receipt of one debt row. A session debt builds the session receipt (station,
     * lines, non-voided payments); a sale debt builds the sale receipt. Nothing is shown
     * when the session or sale is gone.
     */
    fun loadDebtReceipt(debt: DebtRow, shopName: String, playPrefix: String) = guarded {
        _receipt.value = if (debt.kind == KIND_SESSION) {
            val session = container.sessions.get(debt.id)
            if (session == null) {
                null
            } else {
                val stationName = container.stations.get(session.stationId)?.name ?: ""
                val items = container.sales.observeSessionItems(debt.id).first()
                val payments = container.payments.paymentsForSession(debt.id)
                val points = session.customerId?.let { container.customers.get(it)?.points }
                ReceiptModel.fromSession(
                    session = session,
                    stationName = stationName,
                    items = items,
                    payments = payments,
                    playLabel = "$playPrefix ${Formatting.duration(session.accumulatedMillis)}",
                    shopName = shopName,
                    points = points,
                )
            }
        } else {
            val sale = container.sales.get(debt.id)
            if (sale == null) {
                null
            } else {
                val points = sale.customerId?.let { container.customers.get(it)?.points }
                ReceiptModel.fromSale(
                    sale = sale,
                    items = container.sales.itemsOf(debt.id),
                    payments = container.payments.paymentsForSale(debt.id),
                    shopName = shopName,
                    points = points,
                )
            }
        }
    }

    fun dismissReceipt() {
        _receipt.value = null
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
    /**
     * Closes the selected day with the cash the owner counted in the drawer. When
     * [openingCash] is given it is recorded as that day's float first, so a shop that forgot the
     * morning can still enter it at closing time instead of losing the closing.
     */
    fun closeDay(
        actualCash: Money,
        note: String,
        openingCash: Money?,
        onDone: () -> Unit,
    ) = guarded {
        val date = selection.value.anchor
        if (openingCash != null) {
            val saved = container.dayOpenings.setOpeningCash(date, openingCash)
            if (saved is Outcome.Fail) {
                handle(saved) { }
                return@guarded
            }
        }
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

