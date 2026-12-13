package com.deeper.gamedesk.ui.home

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.repo.FinishedSession
import com.deeper.gamedesk.ui.common.CenteredContent
import com.deeper.gamedesk.ui.common.ChipOption
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.FilterChips
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.LoadingState
import com.deeper.gamedesk.ui.common.SectionHeader
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.receipt.ReceiptActionsCard
import com.deeper.gamedesk.ui.receipt.rememberReceiptCsvHeaders
import com.deeper.gamedesk.ui.receipt.rememberReceiptLabels
import com.deeper.gamedesk.ui.session.ExtendSessionDialog
import com.deeper.gamedesk.ui.session.FinishSessionDialog
import com.deeper.gamedesk.ui.session.PaymentDialog
import com.deeper.gamedesk.ui.session.SessionItemsDialog
import com.deeper.gamedesk.ui.session.StartSessionDialog
import com.deeper.gamedesk.ui.theme.Spacing
import com.deeper.gamedesk.ui.theme.WindowClass
import com.deeper.gamedesk.ui.theme.rememberWindowClass
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.delay

/** Arabic words with Western digits, like every other number in the app. */
private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter
    .ofLocalizedDate(FormatStyle.FULL)
    .withLocale(Locale.forLanguageTag("ar-u-nu-latn"))

private fun currentBusinessDate(): LocalDate =
    BusinessDay.dateOf(System.currentTimeMillis(), ZoneId.systemDefault())

/**
 * The dashboard. [onOpenStations] is the working "add a station" path of the empty state: it takes
 * the person to the Stations tab, where stations are created. When it is null the empty state
 * still explains what to do but shows no button.
 */
@Composable
fun HomeScreen(
    viewModel: HomeViewModel = appViewModel { HomeViewModel(it) },
    onOpenStations: (() -> Unit)? = null,
    onOpenSales: (() -> Unit)? = null,
    onOpenCustomers: (() -> Unit)? = null,
    onOpenReports: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val receipt by viewModel.receipt.collectAsStateWithLifecycle()
    val products by viewModel.products.collectAsStateWithLifecycle()
    val insights by viewModel.insights.collectAsStateWithLifecycle()
    val customers by viewModel.customers.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }

    var startForStationId by remember { mutableStateOf<Long?>(null) }
    var finishForStationId by remember { mutableStateOf<Long?>(null) }
    var extendForStationId by remember { mutableStateOf<Long?>(null) }
    var itemsForStationId by remember { mutableStateOf<Long?>(null) }
    var paymentFor by remember { mutableStateOf<FinishedSession?>(null) }
    var openingDay by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf(HomeFilter.ALL) }

    // The stations come from the local database in a blink, but the first emission is an empty
    // placeholder. Until a moment has passed an empty list shows a loading state, not "no stations".
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(700)
        settled = true
    }
    val businessDate by produceState(initialValue = currentBusinessDate()) {
        while (true) {
            delay(60_000)
            value = currentBusinessDate()
        }
    }
    val dateText = remember(businessDate) { DATE_FORMAT.format(businessDate) }

    // Notifications are only needed for the "time is up" alert, so they are requested once, the
    // first time a session with a planned duration is started. Refusing never blocks the session.
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var askedForNotifications by rememberSaveable { mutableStateOf(false) }
    fun askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !askedForNotifications &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askedForNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // While this screen is visible, apply the automatic stop the moment a planned time is over.
    // (When the app is closed the system alarm does it.) Repeating it is harmless.
    val dueSessionIds = state.cards.filter { it.autoStopDue }.mapNotNull { it.session?.id }
    LaunchedEffect(dueSessionIds) {
        dueSessionIds.forEach { viewModel.autoStop(it) }
    }

    val symbol = state.currencySymbol.ifBlank { stringResource(R.string.default_currency_symbol) }
    val receiptLabels = rememberReceiptLabels()
    val receiptCsvHeaders = rememberReceiptCsvHeaders()
    val receiptShopName = state.shopName.ifBlank { stringResource(R.string.app_name) }
    val receiptPlayPrefix = stringResource(R.string.receipt_play)

    val visibleCards = remember(state.cards, filter) { state.cards.forDashboard(filter) }
    val filterOptions = listOf(
        ChipOption(HomeFilter.ALL, stringResource(R.string.home_filter_all), state.cards.countFor(HomeFilter.ALL)),
        ChipOption(HomeFilter.RUNNING, stringResource(R.string.state_running), state.cards.countFor(HomeFilter.RUNNING)),
        ChipOption(HomeFilter.AVAILABLE, stringResource(R.string.state_available), state.cards.countFor(HomeFilter.AVAILABLE)),
        ChipOption(HomeFilter.PAUSED, stringResource(R.string.state_paused), state.cards.countFor(HomeFilter.PAUSED)),
        ChipOption(HomeFilter.MAINTENANCE, stringResource(R.string.state_maintenance), state.cards.countFor(HomeFilter.MAINTENANCE)),
    )

    val liveCards = visibleCards.filter { it.session != null }
    val idleCards = visibleCards.filter { it.session == null }
    val columns = when (rememberWindowClass()) {
        WindowClass.COMPACT -> 2
        WindowClass.MEDIUM -> 3
        WindowClass.EXPANDED -> 4
    }
    val lowStock = products.count { it.trackStock && it.stockQty <= it.lowStockThreshold }

    CenteredContent {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = Spacing.lg,
                top = Spacing.lg,
                end = Spacing.lg,
                bottom = Spacing.xxl + Spacing.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            item(key = "header") {
                HomeHeader(
                    shopName = state.shopName.ifBlank { stringResource(R.string.app_name) },
                    logoUri = state.logoUri,
                    dateText = dateText,
                )
            }
            // Revenue is what the shop earned; collected is what actually reached the drawer.
            // They are two figures with two labels and are never added together.
            item(key = "money") {
                RevenuePanel(summary = state.summary, insights = insights, symbol = symbol)
            }
            item(key = "actions") {
                QuickActions(
                    onSell = onOpenSales,
                    onDevices = onOpenStations,
                    onCustomers = onOpenCustomers,
                    onReports = onOpenReports,
                )
            }
            item(key = "opening") {
                DayOpeningCard(
                    openingCashMinor = state.openingCashMinor,
                    symbol = symbol,
                    onOpen = { openingDay = true },
                )
            }
            receipt?.let { model ->
                item(key = "receipt") {
                    ReceiptActionsCard(
                        model = model,
                        labels = receiptLabels,
                        paymentMethodLabel = model.paymentMethod?.label(),
                        symbol = symbol,
                        csvHeaders = receiptCsvHeaders,
                        onDismiss = { viewModel.dismissReceipt() },
                    )
                }
            }
            if (state.cards.isEmpty()) {
                item(key = "empty") {
                    if (!settled) {
                        LoadingState()
                    } else {
                        EmptyState(
                            icon = Icons.Rounded.SportsEsports,
                            title = stringResource(R.string.home_empty_title),
                            message = stringResource(R.string.home_empty_message),
                            actionLabel = if (onOpenStations != null) stringResource(R.string.action_add_station) else null,
                            onAction = onOpenStations,
                        )
                    }
                }
            } else {
                item(key = "stations-header") {
                    SectionHeader(
                        title = stringResource(R.string.home_floor_title),
                        supporting = stringResource(
                            R.string.home_floor_occupancy,
                            state.summary.running + state.summary.paused,
                            state.summary.total,
                        ),
                    )
                }
                item(key = "filters") {
                    FilterChips(options = filterOptions, selected = filter, onSelect = { filter = it })
                }
                if (visibleCards.isEmpty()) {
                    item(key = "filter-empty") {
                        Text(
                            text = stringResource(R.string.home_filter_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                // Devices being played come first, with their full timer and bill.
                items(liveCards, key = { it.station.id }) { card ->
                    StationCardView(
                        card = card,
                        symbol = symbol,
                        onStart = { startForStationId = card.station.id },
                        onPause = { card.session?.let { viewModel.pause(it.id) } },
                        onResume = { card.session?.let { viewModel.resume(it.id) } },
                        onFinish = { finishForStationId = card.station.id },
                        onExtend = { extendForStationId = card.station.id },
                        onItems = { itemsForStationId = card.station.id },
                    )
                }
                // Free and out-of-order devices are compact tiles, so the whole floor fits a glance.
                items(idleCards.chunked(columns), key = { row -> "idle-" + row.first().station.id }) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                        row.forEach { card ->
                            IdleStationTile(
                                card = card,
                                symbol = symbol,
                                onStart = { startForStationId = card.station.id },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(columns - row.size) { Spacer(modifier = Modifier.weight(1f)) }
                    }
                }
            }
            if (lowStock > 0) {
                item(key = "low-stock") { LowStockNotice(count = lowStock, onOpen = onOpenSales) }
            }
            if (insights.recent.isNotEmpty()) {
                item(key = "recent") { RecentPaymentsCard(payments = insights.recent, symbol = symbol) }
            }
            if (insights.bestSellers.isNotEmpty()) {
                item(key = "best") { BestSellersCard(products = insights.bestSellers, symbol = symbol) }
            }
        }
        SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
    }

    if (openingDay) {
        DayOpeningDialog(
            symbol = symbol,
            currentMinor = state.openingCashMinor,
            onConfirm = { cash -> viewModel.setOpeningCash(cash) { openingDay = false } },
            onDismiss = { openingDay = false },
        )
    }

    val startCard = state.cards.firstOrNull { it.station.id == startForStationId }
    if (startCard != null) {
        StartSessionDialog(
            stationName = startCard.station.name,
            customers = customers,
            onConfirm = { customerId, name, plannedMinutes ->
                if (plannedMinutes != null) askForNotificationsOnce()
                viewModel.startSession(startCard.station.id, customerId, name, plannedMinutes)
                startForStationId = null
            },
            onDismiss = { startForStationId = null },
        )
    }

    // Extending a planned session: 30 minutes, one hour, or a custom amount. The card
    // updates live from the database, so the new planned end shows at once.
    val extendCard = state.cards.firstOrNull { it.station.id == extendForStationId }
    val extendSession = extendCard?.session
    val extendPlanned = extendCard?.plannedMillis
    val extendRemaining = extendCard?.remainingMillis
    if (extendCard != null && extendSession != null && extendPlanned != null && extendRemaining != null) {
        ExtendSessionDialog(
            stationName = extendCard.station.name,
            plannedMillis = extendPlanned,
            remainingMillis = extendRemaining,
            onConfirm = { addedMinutes ->
                extendForStationId = null
                viewModel.extendSession(extendSession.id, addedMinutes)
            },
            onDismiss = { extendForStationId = null },
        )
    }

    // Products of a session: the lists stay live, so stock and the bill update as items are added.
    val itemsCard = state.cards.firstOrNull { it.station.id == itemsForStationId }
    val itemsSession = itemsCard?.session
    if (itemsCard != null && itemsSession != null) {
        val sessionItems by remember(itemsSession.id) { viewModel.itemsOf(itemsSession.id) }
            .collectAsStateWithLifecycle(initialValue = emptyList())
        SessionItemsDialog(
            stationName = itemsCard.station.name,
            symbol = symbol,
            products = products,
            items = sessionItems,
            onAdd = { productId -> viewModel.addItem(itemsSession.id, productId) },
            onRemove = if (state.canVoid) {
                { itemId: Long -> viewModel.voidItem(itemId) }
            } else {
                null
            },
            onDismiss = { itemsForStationId = null },
        )
    }

    val finishCard = state.cards.firstOrNull { it.station.id == finishForStationId }
    if (finishCard != null && finishCard.session != null) {
        FinishSessionDialog(
            card = finishCard,
            symbol = symbol,
            canDiscount = state.canDiscount,
            onConfirm = { discount: Money ->
                finishForStationId = null
                viewModel.finish(finishCard.session.id, discount) { finished ->
                    paymentFor = if (finished.total.isPositive) finished else null
                    // Nothing to pay: the receipt is ready at once.
                    if (!finished.total.isPositive) {
                        viewModel.loadSessionReceipt(finished.sessionId, receiptShopName, receiptPlayPrefix)
                    }
                }
            },
            onDismiss = { finishForStationId = null },
        )
    }

    paymentFor?.let { finished ->
        PaymentDialog(
            finished = finished,
            symbol = symbol,
            methods = state.paymentMethods,
            onConfirm = { amount, method, reference, key, tip ->
                viewModel.pay(finished.sessionId, amount, method, reference, key, tip) {
                    paymentFor = null
                    viewModel.loadSessionReceipt(finished.sessionId, receiptShopName, receiptPlayPrefix)
                }
            },
            onLater = { paymentFor = null },
        )
    }
}
