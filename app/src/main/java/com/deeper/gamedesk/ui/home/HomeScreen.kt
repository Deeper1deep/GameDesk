package com.deeper.gamedesk.ui.home

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.repo.FinishedSession
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.ShopLogoImage
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.StatTile
import com.deeper.gamedesk.ui.common.StatusPill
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
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing
import androidx.compose.ui.unit.dp

private const val WARNING_MILLIS = 5 * 60_000L

@Composable
private fun HomeHeader(shopName: String, logoUri: String?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        modifier = Modifier.fillMaxWidth(),
    ) {
        ShopLogoImage(uriString = logoUri, modifier = Modifier.size(44.dp))
        Text(
            text = shopName.ifBlank { stringResource(R.string.app_name) },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
fun HomeScreen(viewModel: HomeViewModel = appViewModel { HomeViewModel(it) }) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val receipt by viewModel.receipt.collectAsStateWithLifecycle()
    val products by viewModel.products.collectAsStateWithLifecycle()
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

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            item { HomeHeader(state.shopName, state.logoUri) }
            item { SummarySection(state.summary, symbol) }
            item {
                DayOpeningCard(
                    openingCashMinor = state.openingCashMinor,
                    symbol = symbol,
                    onOpen = { openingDay = true },
                )
            }
            receipt?.let { model ->
                item {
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
                item {
                    Text(
                        text = stringResource(R.string.home_no_stations),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else {
                items(state.cards, key = { it.station.id }) { card ->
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

@Composable
private fun SummarySection(summary: HomeSummary, symbol: String) {
    val tokens = GameDeskTokens.colors
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            StatTile(
                label = stringResource(R.string.home_total_stations),
                value = summary.total.toString(),
                caption = if (summary.maintenance > 0) {
                    stringResource(R.string.home_maintenance_caption, summary.maintenance)
                } else {
                    null
                },
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.home_available),
                value = summary.available.toString(),
                accent = tokens.success,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            StatTile(
                label = stringResource(R.string.home_running),
                value = summary.running.toString(),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.home_paused),
                value = summary.paused.toString(),
                accent = tokens.warning,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            StatTile(
                label = stringResource(R.string.home_revenue_today),
                value = Formatting.moneyWithSymbol(Money(summary.revenueTodayMinor), symbol),
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.home_collected_today),
                value = Formatting.moneyWithSymbol(Money(summary.collectedTodayMinor), symbol),
                accent = tokens.success,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * The big timer of a station with a session. An open-ended session counts up. A session with a
 * planned duration counts DOWN, turns amber in the last minutes and red when the time is over,
 * then shows the overtime with a plus sign. The elapsed time stays visible underneath.
 */
@Composable
private fun TimerBlock(card: StationCard) {
    val tokens = GameDeskTokens.colors
    val remaining = card.remainingMillis
    val timerStyle = MaterialTheme.typography.displaySmall.copy(
        fontFamily = FontFamily.Monospace,
        textDirection = TextDirection.Ltr,
    )

    if (remaining == null) {
        Text(
            text = Formatting.duration(card.activeMillis),
            style = timerStyle,
            fontWeight = FontWeight.Bold,
            color = if (card.state == CardState.PAUSED) tokens.warning else MaterialTheme.colorScheme.onSurface,
        )
        return
    }

    val labelRes = when {
        remaining > 0 -> R.string.label_time_left
        card.state == CardState.RUNNING && remaining < 0 -> R.string.label_overtime
        else -> R.string.label_time_up
    }
    val color = when {
        remaining <= 0 -> tokens.danger
        remaining <= WARNING_MILLIS || card.state == CardState.PAUSED -> tokens.warning
        else -> MaterialTheme.colorScheme.onSurface
    }
    Text(
        text = stringResource(labelRes),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = if (remaining >= 0) Formatting.duration(remaining) else "+" + Formatting.duration(-remaining),
        style = timerStyle,
        fontWeight = FontWeight.Bold,
        color = color,
    )
    Text(
        text = stringResource(R.string.label_elapsed) + ": " + Formatting.duration(card.activeMillis),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun StationCardView(
    card: StationCard,
    symbol: String,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    onExtend: () -> Unit,
    onItems: () -> Unit,
) {
    val tokens = GameDeskTokens.colors
    val (stateText, stateColor) = when (card.state) {
        CardState.AVAILABLE -> stringResource(R.string.state_available) to tokens.success
        CardState.RUNNING -> stringResource(R.string.state_running) to MaterialTheme.colorScheme.primary
        CardState.PAUSED -> stringResource(R.string.state_paused) to tokens.warning
        CardState.MAINTENANCE -> stringResource(R.string.state_maintenance) to tokens.danger
    }

    GDCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = card.station.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.station_number_and_type, card.station.number, card.station.type.label()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusPill(text = stateText, color = stateColor)
        }

        val session = card.session
        if (session != null) {
            TimerBlock(card)
            session.customerName?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = stringResource(
                        R.string.label_rate_per_hour,
                        Formatting.moneyWithSymbol(Money(session.hourlyRateMinor), symbol),
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // The running bill: play time plus the products added so far.
                Text(
                    text = Formatting.moneyWithSymbol(Money(card.playChargeMinor + card.itemsMinor), symbol),
                    fontWeight = FontWeight.Bold,
                )
            }
            if (card.itemsMinor > 0) {
                Text(
                    text = stringResource(
                        R.string.label_items_in_card,
                        Formatting.moneyWithSymbol(Money(card.itemsMinor), symbol),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            GDButton(
                text = stringResource(R.string.action_add_products),
                onClick = onItems,
                style = GDButtonStyle.SECONDARY,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = stringResource(
                    R.string.label_rate_per_hour,
                    Formatting.moneyWithSymbol(Money(card.station.hourlyRateMinor), symbol),
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        when (card.state) {
            CardState.AVAILABLE -> GDButton(
                text = stringResource(R.string.action_start),
                onClick = onStart,
                modifier = Modifier.fillMaxWidth(),
            )
            CardState.RUNNING -> Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                GDButton(
                    text = stringResource(R.string.action_pause),
                    onClick = onPause,
                    style = GDButtonStyle.SECONDARY,
                    modifier = Modifier.weight(1f),
                )
                GDButton(
                    text = stringResource(R.string.action_finish),
                    onClick = onFinish,
                    style = GDButtonStyle.DANGER,
                    modifier = Modifier.weight(1f),
                )
            }
            CardState.PAUSED -> Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                GDButton(
                    text = stringResource(R.string.action_resume),
                    onClick = onResume,
                    modifier = Modifier.weight(1f),
                )
                GDButton(
                    text = stringResource(R.string.action_finish),
                    onClick = onFinish,
                    style = GDButtonStyle.DANGER,
                    modifier = Modifier.weight(1f),
                )
            }
            CardState.MAINTENANCE -> Text(
                text = stringResource(R.string.station_in_maintenance),
                color = tokens.danger,
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        // A planned session can be extended from its card — while it is running, while
        // it is paused, and after it stopped at its planned end.
        if (session != null && card.plannedMillis != null) {
            GDButton(
                text = stringResource(R.string.action_extend),
                onClick = onExtend,
                style = GDButtonStyle.SECONDARY,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

