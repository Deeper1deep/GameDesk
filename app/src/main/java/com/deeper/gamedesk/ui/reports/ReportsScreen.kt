package com.deeper.gamedesk.ui.reports

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.ListPanel
import com.deeper.gamedesk.ui.common.PanelDivider
import com.deeper.gamedesk.ui.common.SegmentedControl
import com.deeper.gamedesk.ui.common.StateLabel
import com.deeper.gamedesk.ui.common.TrendChart
import com.deeper.gamedesk.ui.theme.GDText
import com.deeper.gamedesk.ui.common.Bar
import com.deeper.gamedesk.ui.common.BarChart
import com.deeper.gamedesk.ui.common.ShareBar
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.DailyClosing
import com.deeper.gamedesk.data.db.DebtRow
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.repo.PeriodReport
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.StatTile
import com.deeper.gamedesk.ui.common.StatusPill
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.common.AppScreenHeader
import com.deeper.gamedesk.ui.receipt.ReceiptActionsCard
import com.deeper.gamedesk.ui.receipt.rememberReceiptCsvHeaders
import com.deeper.gamedesk.ui.receipt.rememberReceiptLabels
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing
import java.time.Instant
import java.time.ZoneId

@StringRes
private fun PeriodMode.labelRes(): Int = when (this) {
    PeriodMode.DAY -> R.string.reports_mode_day
    PeriodMode.LAST_7_DAYS -> R.string.reports_mode_week
    PeriodMode.MONTH -> R.string.reports_mode_month
    PeriodMode.CUSTOM -> R.string.reports_mode_custom
}

private fun rangeLabel(selection: PeriodSelection): String = when {
    selection.mode == PeriodMode.MONTH -> selection.startDate.toString().take(7)
    selection.startDate == selection.endDate -> selection.startDate.toString()
    else -> "${selection.startDate} — ${selection.endDate}"
}

private fun dateText(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate().toString()

@Composable
fun ReportsScreen(viewModel: ReportsViewModel = appViewModel { ReportsViewModel(it) }) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val receipt by viewModel.receipt.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }

    var showCustomPicker by remember { mutableStateOf(false) }
    var payingDebt by remember { mutableStateOf<DebtRow?>(null) }
    var showClosing by remember { mutableStateOf(false) }
    var showReopen by remember { mutableStateOf(false) }

    val symbol = state.currencySymbol.ifBlank { stringResource(R.string.default_currency_symbol) }
    val receiptLabels = rememberReceiptLabels()
    val receiptCsvHeaders = rememberReceiptCsvHeaders()
    val receiptShopName = state.shopName.ifBlank { stringResource(R.string.app_name) }
    val receiptPlayPrefix = stringResource(R.string.receipt_play)
    fun money(minor: Long): String = Formatting.moneyWithSymbol(Money(minor), symbol)

    val selection = state.selection
    val report = state.report

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            if (selection == null || report == null) {
                item {
                    Text(
                        text = stringResource(R.string.reports_loading),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                item {
                    AppScreenHeader(
                        title = stringResource(R.string.nav_reports),
                        // The range itself is the navigator below, so the header names the period.
                        subtitle = stringResource(selection.mode.labelRes()),
                    )
                }
                item {
                    PeriodSelector(
                        selection = selection,
                        today = state.today,
                        onMode = { mode ->
                            if (mode == PeriodMode.CUSTOM) showCustomPicker = true else viewModel.setMode(mode)
                        },
                        onShift = { direction -> viewModel.shift(direction) },
                    )
                }
                val noData = report.totalSales.minor == 0L && report.collected.minor == 0L &&
                    report.expenses.minor == 0L && report.sessionsCount == 0
                if (noData) {
                    item {
                        EmptyState(
                            icon = Icons.Rounded.BarChart,
                            title = stringResource(R.string.reports_empty_title),
                            message = stringResource(R.string.reports_empty_message),
                        )
                    }
                } else {
                    item { FiguresSection(report, symbol) }
                }
                if (state.daily.size >= 2 && state.daily.any { it.minor > 0 }) {
                    item {
                        ReportPanel(stringResource(R.string.report_section_trend)) {
                            val step = if (state.daily.size <= 7) 1 else (state.daily.size + 5) / 6
                            TrendChart(
                                values = state.daily.map { it.minor },
                                labels = state.daily.mapIndexed { index, day ->
                                    if (index % step == 0) day.date.dayOfMonth.toString() else ""
                                },
                                color = GameDeskTokens.colors.chart[0],
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                spoken = state.daily.joinToString("، ") { "${it.date} ${money(it.minor)}" },
                                height = 120.dp,
                            )
                        }
                    }
                }
                if (report.playRevenue.isPositive || report.productsRevenue.isPositive) {
                    item {
                        val peak = maxOf(report.playRevenue.minor, report.productsRevenue.minor, 1L).toFloat()
                        ReportPanel(stringResource(R.string.report_section_sources)) {
                            ShareBar(
                                label = stringResource(R.string.report_play_revenue),
                                value = money(report.playRevenue.minor),
                                fraction = report.playRevenue.minor / peak,
                                color = GameDeskTokens.colors.chart[0],
                            )
                            ShareBar(
                                label = stringResource(R.string.report_products_revenue),
                                value = money(report.productsRevenue.minor),
                                fraction = report.productsRevenue.minor / peak,
                                color = GameDeskTokens.colors.chart[1],
                            )
                        }
                    }
                }
                if (!noData) item { BreakdownCard(report, symbol) }
                if (report.openSessions > 0) {
                    item {
                        Text(
                            text = stringResource(R.string.report_open_sessions, report.openSessions),
                            style = MaterialTheme.typography.bodySmall,
                            color = GameDeskTokens.colors.warning,
                        )
                    }
                }
                if (selection.mode == PeriodMode.DAY) {
                    item {
                        ClosingSection(
                            closing = state.closingOfDay,
                            // A day can only be closed once it is over, and only
                            // with DAY_CLOSING (repository enforces it too).
                            canClose = selection.anchor < state.today && state.canCloseDay,
                            canReopen = state.canCloseDay,
                            symbol = symbol,
                            onClose = { showClosing = true },
                            onReopen = { showReopen = true },
                        )
                    }
                }

                val methods = PaymentMethod.entries.mapNotNull { method ->
                    report.collectedByMethod[method]?.takeIf { it.isPositive }?.let { method to it }
                }
                if (methods.isNotEmpty()) {
                    item {
                        ReportPanel(stringResource(R.string.report_section_collected)) {
                            val peak = methods.maxOf { it.second.minor }.coerceAtLeast(1L).toFloat()
                            methods.forEach { (method, amount) ->
                                ShareBar(
                                    label = method.label(),
                                    value = Formatting.moneyWithSymbol(amount, symbol),
                                    fraction = amount.minor / peak,
                                    color = GameDeskTokens.colors.chart[2],
                                )
                            }
                        }
                    }
                }

                if (state.stations.isNotEmpty()) {
                    item {
                        ReportPanel(stringResource(R.string.report_section_stations)) {
                            val peak = state.stations.maxOf { it.revenueMinor }.coerceAtLeast(1L).toFloat()
                            state.stations.forEach { station ->
                                ShareBar(
                                    label = station.name,
                                    value = money(station.revenueMinor),
                                    supporting = stringResource(
                                        R.string.report_station_line,
                                        station.sessionsCount,
                                        Formatting.duration(station.activeMillis),
                                    ),
                                    fraction = station.revenueMinor / peak,
                                    color = GameDeskTokens.colors.chart[0],
                                )
                            }
                        }
                    }
                }

                if (state.topProducts.isNotEmpty()) {
                    item {
                        ReportPanel(stringResource(R.string.report_section_products)) {
                            val peak = state.topProducts.maxOf { it.quantity }.coerceAtLeast(1).toFloat()
                            state.topProducts.forEach { product ->
                                ShareBar(
                                    label = product.name,
                                    value = money(product.amountMinor),
                                    supporting = stringResource(R.string.report_product_line, product.quantity),
                                    fraction = product.quantity / peak,
                                    color = GameDeskTokens.colors.chart[1],
                                )
                            }
                        }
                    }
                }

                item {
                    val totalDebt = state.debts.sumOf { it.totalMinor - it.paidMinor }
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        SectionTitle(stringResource(R.string.report_section_debts))
                        Text(
                            text = if (state.debts.isEmpty()) {
                                stringResource(R.string.report_debts_empty)
                            } else {
                                stringResource(R.string.report_debts_total, money(totalDebt))
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(state.debts, key = { "${it.kind}-${it.id}" }) { debt ->
                    GDCard(modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = debt.customerName ?: stringResource(R.string.report_debt_customer_unknown),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = stringResource(
                                        if (debt.kind == "SESSION") R.string.report_debt_session else R.string.report_debt_sale,
                                    ) + " • " + dateText(debt.atWall),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.report_debt_remaining,
                                        money(debt.totalMinor - debt.paidMinor),
                                        money(debt.totalMinor),
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = GameDeskTokens.colors.warning,
                                )
                            }
                            TextButton(onClick = { viewModel.loadDebtReceipt(debt, receiptShopName, receiptPlayPrefix) }) {
                                Text(stringResource(R.string.receipt_show))
                            }
                            TextButton(onClick = { payingDebt = debt }) {
                                Text(stringResource(R.string.action_pay_debt))
                            }
                        }
                    }
                }

                receipt?.let { model ->
                    item {
                        ReceiptActionsCard(
                            model = model,
                            labels = receiptLabels,
                            paymentMethodLabel = model.paymentMethod?.label(),
                            symbol = symbol,
                            csvHeaders = receiptCsvHeaders,
                            logoUri = state.logoUri,
                            onDismiss = { viewModel.dismissReceipt() },
                        )
                    }
                }

                if (state.closings.isNotEmpty()) {
                    item { SectionTitle(stringResource(R.string.section_closings_history)) }
                    items(state.closings, key = { it.id }) { closing ->
                        GDCard(modifier = Modifier.fillMaxWidth()) {
                            Text(closing.businessDate, fontWeight = FontWeight.Bold)
                            Text(
                                text = stringResource(
                                    R.string.closing_history_line,
                                    money(closing.expectedCashMinor),
                                    money(closing.actualCashMinor),
                                    money(closing.differenceMinor),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (closing.differenceMinor == 0L) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    GameDeskTokens.colors.warning
                                },
                            )
                        }
                    }
                }
            }
        }
        SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
    }

    if (showCustomPicker) {
        CustomRangeDialog(
            onConfirm = { start, end ->
                viewModel.setCustomRange(start, end)
                showCustomPicker = false
            },
            onDismiss = { showCustomPicker = false },
        )
    }

    payingDebt?.let { debt ->
        DebtPaymentDialog(
            debt = debt,
            symbol = symbol,
            methods = state.paymentMethods,
            onConfirm = { amount, method, reference, key ->
                viewModel.payDebt(debt, amount, method, reference, key) { payingDebt = null }
            },
            onDismiss = { payingDebt = null },
        )
    }

    if (showClosing && selection != null && report != null) {
        DayClosingDialog(
            date = selection.anchor,
            report = report,
            symbol = symbol,
            openingCashMinor = state.openingCashMinor,
            onConfirm = { actual, note, opening ->
                viewModel.closeDay(actual, note, opening) { showClosing = false }
            },
            onDismiss = { showClosing = false },
        )
    }

    if (showReopen && selection != null && state.closingOfDay != null) {
        ReopenDayDialog(
            date = selection.anchor,
            onConfirm = {
                viewModel.reopenDay(selection.anchor) { showReopen = false }
            },
            onDismiss = { showReopen = false },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun KeyValue(
    label: String,
    value: String,
    bold: Boolean = false,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, color = valueColor)
    }
}

/** A titled panel for one analysis block: a quiet surface, a heading, then its content. */
@Composable
private fun ReportPanel(title: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    ListPanel {
        Column(
            modifier = Modifier.padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            SectionTitle(title)
            content()
        }
    }
}

/**
 * Date filtering in two quiet steps: a segmented control for the kind of period, and below it a
 * navigator that shows the exact range with previous / next arrows.
 */
@Composable
private fun PeriodSelector(
    selection: PeriodSelection,
    today: java.time.LocalDate,
    onMode: (PeriodMode) -> Unit,
    onShift: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SegmentedControl(
            options = PeriodMode.entries,
            selected = selection.mode,
            label = { stringResource(it.labelRes()) },
            onSelect = onMode,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = { onShift(-1) }, enabled = selection.mode != PeriodMode.CUSTOM) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_previous))
            }
            Text(
                text = rangeLabel(selection),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            IconButton(onClick = { onShift(1) }, enabled = selection.canGoForward(today)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = stringResource(R.string.action_next))
            }
        }
    }
}

/**
 * The figures of the period as one hierarchy: total sales as the lead number, how much of it has
 * been collected as a bar, the three flows (collected, outstanding, expenses) side by side, and the
 * cash positions as quiet rows underneath.
 */
@Composable
private fun FiguresSection(report: PeriodReport, symbol: String) {
    val tokens = GameDeskTokens.colors
    val scheme = MaterialTheme.colorScheme
    fun text(money: Money) = Formatting.moneyWithSymbol(money, symbol)
    val total = report.totalSales.minor
    val collectedShare = if (total > 0) (report.collected.minor.toFloat() / total).coerceIn(0f, 1f) else 0f
    ListPanel {
        Column(modifier = Modifier.padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Column {
                Text(
                    text = stringResource(R.string.report_total_sales),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
                Text(text = text(report.totalSales), style = GDText.figureHero, color = scheme.onSurface, maxLines = 1)
            }
            if (total > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 8.dp, max = 8.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(scheme.surfaceVariant),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(collectedShare)
                            .heightIn(min = 8.dp, max = 8.dp)
                            .background(tokens.success),
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                FlowFigure(stringResource(R.string.report_collected), text(report.collected), tokens.success, Modifier.weight(1f))
                FlowFigure(stringResource(R.string.report_outstanding), text(report.outstanding), tokens.warning, Modifier.weight(1f))
                FlowFigure(stringResource(R.string.report_expenses), text(report.expenses), tokens.danger, Modifier.weight(1f))
            }
        }
        PanelDivider(inset = 0.dp)
        Column(
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            KeyValue(stringResource(R.string.report_net_cash), text(report.netCashFlow), bold = true)
            KeyValue(stringResource(R.string.report_expected_cash), text(report.expectedCash))
            if (report.tips.isPositive) {
                KeyValue(stringResource(R.string.report_tips), text(report.tips), valueColor = tokens.success)
                KeyValue(stringResource(R.string.report_total_revenue), text(report.totalRevenue), bold = true)
            }
        }
    }
}

@Composable
private fun FlowFigure(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        StateLabel(text = label, color = color)
        Text(text = value, style = GDText.figureSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

@Composable
private fun BreakdownCard(report: PeriodReport, symbol: String) {
    fun text(money: Money) = Formatting.moneyWithSymbol(money, symbol)
    ReportPanel(stringResource(R.string.report_section_breakdown)) {
        KeyValue(stringResource(R.string.report_play_revenue), text(report.playRevenue))
        KeyValue(stringResource(R.string.report_products_revenue), text(report.productsRevenue))
        if (report.discounts.isPositive) {
            KeyValue(stringResource(R.string.report_discounts), "- " + text(report.discounts))
        }
        KeyValue(stringResource(R.string.report_total_sales), text(report.totalSales), bold = true)
        if (report.tips.isPositive) {
            KeyValue(stringResource(R.string.report_tips), text(report.tips))
            KeyValue(stringResource(R.string.report_total_revenue), text(report.totalRevenue), bold = true)
        }
        KeyValue(stringResource(R.string.report_sessions_count), report.sessionsCount.toString())
        KeyValue(stringResource(R.string.report_play_time), Formatting.duration(report.activeMillis))
    }
}

@Composable
private fun ClosingSection(
    closing: DailyClosing?,
    canClose: Boolean,
    canReopen: Boolean,
    symbol: String,
    onClose: () -> Unit,
    onReopen: () -> Unit,
) {
    val tokens = GameDeskTokens.colors
    fun text(minor: Long) = Formatting.moneyWithSymbol(Money(minor), symbol)

    if (closing == null) {
        if (canClose) {
            GDButton(
                text = stringResource(R.string.action_close_day),
                onClick = onClose,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = stringResource(R.string.closing_too_early),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    GDCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionTitle(stringResource(R.string.section_day_closing))
            StatusPill(stringResource(R.string.label_day_closed), tokens.success)
        }
        KeyValue(stringResource(R.string.closing_expected_cash), text(closing.expectedCashMinor))
        KeyValue(stringResource(R.string.closing_actual_cash), text(closing.actualCashMinor))
        KeyValue(
            label = stringResource(R.string.closing_difference),
            value = text(closing.differenceMinor),
            bold = true,
            valueColor = if (closing.differenceMinor == 0L) tokens.success else tokens.warning,
        )
        closing.note?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            text = stringResource(R.string.closing_done_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (canReopen) {
            TextButton(onClick = onReopen) { Text(stringResource(R.string.action_reopen_day)) }
        }
    }
}

