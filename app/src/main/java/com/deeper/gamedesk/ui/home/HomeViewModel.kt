package com.deeper.gamedesk.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.BillingEngine
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.PlannedTime
import com.deeper.gamedesk.billing.SessionClock
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.ProductSold
import com.deeper.gamedesk.data.db.RecentPayment
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.db.Session
import com.deeper.gamedesk.data.db.SessionItem
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.clockState
import com.deeper.gamedesk.data.db.enabledMethods
import com.deeper.gamedesk.data.db.pricing
import com.deeper.gamedesk.data.repo.FinishedSession
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.receipt.ReceiptModel
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.UiMessage
import com.deeper.gamedesk.ui.common.messageRes
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class CardState { AVAILABLE, RUNNING, PAUSED, MAINTENANCE }

/** Everything one station card needs to draw itself at one instant. */
data class StationCard(
    val station: Station,
    val session: Session?,
    val state: CardState,
    val activeMillis: Long,
    val playChargeMinor: Long,
    /** Products on the session so far (cancelled lines excluded). */
    val itemsMinor: Long = 0L,
    /** Planned duration of the session, or null for an open-ended one. */
    val plannedMillis: Long? = null,
    /** Time left of the plan; zero or negative once it is over. Null for open-ended sessions. */
    val remainingMillis: Long? = null,
    /** True when the automatic stop is armed and the planned time has been reached. */
    val autoStopDue: Boolean = false,
)

data class HomeSummary(
    val total: Int = 0,
    val available: Int = 0,
    val running: Int = 0,
    val paused: Int = 0,
    val maintenance: Int = 0,
    val revenueTodayMinor: Long = 0L,
    val collectedTodayMinor: Long = 0L,
)

data class HomeUiState(
    val cards: List<StationCard> = emptyList(),
    val summary: HomeSummary = HomeSummary(),
    /** Shop name from settings; blank means the screen should use the app name. */
    val shopName: String = "",
    /** Shop logo URI from settings, or null when none was chosen. */
    val logoUri: String? = null,
    /** Raw symbol from settings; blank means the screen should use its default. */
    val currencySymbol: String = "",
    /** Payment methods the payment dialog may offer, from settings. */
    val paymentMethods: List<PaymentMethod> = PaymentMethod.entries,
    /** Cash the drawer started today with, or null when it was not recorded yet. */
    val openingCashMinor: Long? = null,
    /** Presentation gates; the repositories enforce APPLY_DISCOUNT / VOID_SALE. */
    val canDiscount: Boolean = true,
    val canVoid: Boolean = true,
)

data class DayRevenue(val date: LocalDate, val minor: Long)

/**
 * History for the dashboard. It needs VIEW_REPORTS, so [allowed] is false for a cashier and the
 * dashboard then shows only today's live figures. Revenue here means the same thing as the
 * "revenue today" figure above it (finished device sessions), so the two can never disagree.
 */
data class HomeInsights(
    val allowed: Boolean = false,
    /** The last seven business days, oldest first; the last one is today. */
    val week: List<DayRevenue> = emptyList(),
    val monthMinor: Long = 0L,
    val recent: List<RecentPayment> = emptyList(),
    /** Best-selling products of this month. */
    val bestSellers: List<ProductSold> = emptyList(),
)

class HomeViewModel(private val container: AppContainer) : ViewModel() {

    private data class DayRange(val from: Long, val to: Long)

    // Drives the on-screen timers. It only refreshes what is drawn: the database is never written
    // to by the ticker, and each tick recomputes time from the stored timestamps.
    private val tick: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(1_000)
        }
    }

    private val today: Flow<DayRange> = tick
        .map {
            val zone = ZoneId.systemDefault()
            val date = BusinessDay.dateOf(container.time.wallMillis(), zone)
            DayRange(BusinessDay.startOf(date, zone), BusinessDay.endExclusiveOf(date, zone))
        }
        .distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val todayMoney: Flow<Pair<Long, Long>> = today.flatMapLatest { range ->
        combine(
            container.sessions.observeRevenueBetween(range.from, range.to),
            container.payments.observeCollectedBetween(range.from, range.to),
        ) { revenue, collected -> revenue to collected }
    }

    /** Today's opening float, re-read when the business day changes. Null means not recorded. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val todayOpening: Flow<Long?> = today.flatMapLatest { range ->
        container.dayOpenings.observe(BusinessDay.dateOf(range.from, ZoneId.systemDefault()))
            .map { it?.openingCashMinor }
    }

    // Open sessions together with the product total of each (session id -> minor units).
    private val openSessions: Flow<Pair<List<Session>, Map<Long, Long>>> = combine(
        container.sessions.observeOpen(),
        container.sales.observeOpenItemTotals(),
    ) { open, totals -> open to totals.associate { it.sessionId to it.totalMinor } }

    private val baseState: Flow<HomeUiState> = combine(
        container.stations.observeActive(),
        openSessions,
        container.settings.observe(),
        todayMoney,
        tick,
    ) { stations, open, settings, money, _ ->
        buildState(stations, open.first, open.second, settings, money.first, money.second)
    }

    val state: StateFlow<HomeUiState> =
        combine(baseState, container.auth.state, todayOpening) { loaded, auth, opening ->
            loaded.copy(
                canDiscount = auth.can(AppPermission.APPLY_DISCOUNT),
                canVoid = auth.can(AppPermission.VOID_SALE),
                openingCashMinor = opening,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    @OptIn(ExperimentalCoroutinesApi::class)
    val insights: StateFlow<HomeInsights> = combine(
        today,
        container.auth.state,
        container.reports.observeChanges(),
    ) { range, auth, _ -> range to auth.can(AppPermission.VIEW_REPORTS) }
        .mapLatest { (range, allowed) -> if (allowed) loadInsights(range.from, range.to) else HomeInsights() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeInsights())

    private suspend fun loadInsights(todayFrom: Long, todayTo: Long): HomeInsights {
        val zone = ZoneId.systemDefault()
        val date = BusinessDay.dateOf(todayFrom, zone)
        val week = (6 downTo 0).map { back ->
            val day = date.minusDays(back.toLong())
            val from = BusinessDay.startOf(day, zone)
            val to = BusinessDay.endExclusiveOf(day, zone)
            DayRevenue(day, container.sessions.observeRevenueBetween(from, to).first())
        }
        val monthFrom = BusinessDay.startOf(date.withDayOfMonth(1), zone)
        return HomeInsights(
            allowed = true,
            week = week,
            monthMinor = container.sessions.observeRevenueBetween(monthFrom, todayTo).first(),
            recent = (container.reports.recentPayments(5) as? Outcome.Ok)?.value ?: emptyList(),
            bestSellers = (container.reports.topProducts(monthFrom, todayTo, 3) as? Outcome.Ok)?.value ?: emptyList(),
        )
    }

    /** The receipt of the session that just finished, shown until dismissed. */
    private val _receipt = MutableStateFlow<ReceiptModel?>(null)
    val receipt: StateFlow<ReceiptModel?> = _receipt.asStateFlow()

    /** Products that can be sold, for the "add products" picker. */
    val products: StateFlow<List<Product>> = container.products.observeActive()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Active customers, for the customer picker in the start-session dialog. */
    val customers: StateFlow<List<Customer>> = container.customers.observeActive()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Product lines of one session, live. */
    fun itemsOf(sessionId: Long): Flow<List<SessionItem>> = container.sales.observeSessionItems(sessionId)

    private fun buildState(
        stations: List<Station>,
        open: List<Session>,
        itemTotals: Map<Long, Long>,
        settings: ShopSettings,
        revenue: Long,
        collected: Long,
    ): HomeUiState {
        val openById = open.associateBy { it.id }
        val cards = stations.map { station ->
            val session = station.activeSessionId?.let { openById[it] }
            if (session != null) {
                val active = SessionClock.activeMillis(session.clockState(), container.time)
                val planned = session.plannedMillis
                // The bill never runs past the planned end: what the card shows is what
                // finish() will charge. The elapsed time itself stays real (it can show
                // overtime); only the money is capped.
                val billable = PlannedTime.cappedActiveMillis(planned, active)
                StationCard(
                    station = station,
                    session = session,
                    state = if (session.status == SessionStatus.PAUSED) CardState.PAUSED else CardState.RUNNING,
                    activeMillis = active,
                    playChargeMinor = BillingEngine.sessionCharge(billable, session.pricing).minor,
                    itemsMinor = itemTotals[session.id] ?: 0L,
                    plannedMillis = planned,
                    remainingMillis = planned?.let { PlannedTime.remainingMillis(it, active) },
                    autoStopDue = session.status == SessionStatus.RUNNING &&
                        PlannedTime.autoStopDue(planned, active),
                )
            } else {
                StationCard(
                    station = station,
                    session = null,
                    state = if (station.status == StationStatus.MAINTENANCE) CardState.MAINTENANCE else CardState.AVAILABLE,
                    activeMillis = 0L,
                    playChargeMinor = 0L,
                )
            }
        }
        val summary = HomeSummary(
            total = cards.size,
            available = cards.count { it.state == CardState.AVAILABLE },
            running = cards.count { it.state == CardState.RUNNING },
            paused = cards.count { it.state == CardState.PAUSED },
            maintenance = cards.count { it.state == CardState.MAINTENANCE },
            revenueTodayMinor = revenue,
            collectedTodayMinor = collected,
        )
        return HomeUiState(
            cards = cards,
            summary = summary,
            shopName = settings.shopName,
            logoUri = settings.logoUri,
            currencySymbol = settings.currencySymbol,
            paymentMethods = settings.enabledMethods(),
        )
    }

    // ---- actions -------------------------------------------------------------------------

    private val messageChannel = Channel<UiMessage>(Channel.BUFFERED)
    val messages: Flow<UiMessage> = messageChannel.receiveAsFlow()

    // Rapid repeated taps are ignored while an action is still running. The database rules
    // (compare-and-set station claim, state checks, idempotency keys) are the real protection.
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

    private suspend fun report(outcome: Outcome<*>) {
        if (outcome is Outcome.Fail) messageChannel.send(UiMessage(outcome.reason.messageRes()))
    }

    /** Records the cash the drawer starts today with. Recording it again replaces today's figure. */
    fun setOpeningCash(cash: Money, onDone: () -> Unit) = guarded {
        val date = BusinessDay.dateOf(container.time.wallMillis(), ZoneId.systemDefault())
        val outcome = container.dayOpenings.setOpeningCash(date, cash)
        report(outcome)
        if (outcome is Outcome.Ok) onDone()
    }

    /** [plannedMinutes] null means an open-ended session. [customerId] links the session to a customer record; null is a walk-in. */
    fun startSession(stationId: Long, customerId: Long?, customerName: String, plannedMinutes: Int?) = guarded {
        val plannedMillis = plannedMinutes?.let { it * MILLIS_PER_MINUTE }
        report(container.sessions.start(stationId, customerName, plannedMillis, customerId))
    }

    fun pause(sessionId: Long) = guarded { report(container.sessions.pause(sessionId)) }

    fun resume(sessionId: Long) = guarded { report(container.sessions.resume(sessionId)) }

    /** Extends a planned session by [addedMinutes]. The new planned end is shown live on the card. */
    fun extendSession(sessionId: Long, addedMinutes: Int) = guarded {
        report(container.sessions.extend(sessionId, addedMinutes * MILLIS_PER_MINUTE))
    }

    /**
     * Applies the automatic stop of a session whose planned time is over. Not guarded, because it
     * is triggered by the screen itself and is safe to repeat: it does nothing if already stopped.
     */
    fun autoStop(sessionId: Long) {
        viewModelScope.launch { container.sessions.autoStopIfDue(sessionId) }
    }

    /** Puts one unit of a product on the session's bill (and takes it from stock). */
    fun addItem(sessionId: Long, productId: Long) = guarded {
        report(container.sales.addToSession(sessionId, productId, 1))
    }

    /** Cancels one product line of an open session and returns it to stock. */
    fun voidItem(itemId: Long) = guarded { report(container.sales.voidSessionItem(itemId)) }

    fun finish(sessionId: Long, discount: Money, onFinished: (FinishedSession) -> Unit) = guarded {
        when (val outcome = container.sessions.finish(sessionId, discount)) {
            is Outcome.Ok -> onFinished(outcome.value)
            is Outcome.Fail -> report(outcome)
        }
    }

    fun pay(
        sessionId: Long,
        amount: Money,
        method: PaymentMethod,
        reference: String,
        idempotencyKey: String,
        tip: Boolean,
        onDone: () -> Unit,
    ) = guarded {
        when (val outcome = container.payments.paySession(sessionId, amount, method, reference, idempotencyKey, tip)) {
            is Outcome.Ok -> {
                messageChannel.send(UiMessage(R.string.msg_payment_saved))
                onDone()
            }
            is Outcome.Fail -> report(outcome)
        }
    }

    /**
     * Builds the receipt of a finished session: the session row, its station name, its
     * product lines, and its non-voided payments. [playPrefix] is the "وقت اللعب" label; the
     * duration comes from the finished row's accumulated time. The receipt also carries
     * the customer's current points balance when the session belongs to a customer.
     * Nothing is shown when the session is gone.
     */
    fun loadSessionReceipt(sessionId: Long, shopName: String, playPrefix: String) {
        viewModelScope.launch {
            val session = container.sessions.get(sessionId) ?: return@launch
            val stationName = container.stations.get(session.stationId)?.name ?: ""
            val items = container.sales.observeSessionItems(sessionId).first()
            val payments = container.payments.paymentsForSession(sessionId)
            val points = session.customerId?.let { container.customers.get(it)?.points }
            _receipt.value = ReceiptModel.fromSession(
                session = session,
                stationName = stationName,
                items = items,
                payments = payments,
                playLabel = "$playPrefix ${Formatting.duration(session.accumulatedMillis)}",
                shopName = shopName,
                points = points,
            )
        }
    }

    fun dismissReceipt() {
        _receipt.value = null
    }

    private companion object {
        const val MILLIS_PER_MINUTE = 60_000L
    }
}

