package com.deeper.gamedesk.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.ProductSold
import com.deeper.gamedesk.data.db.RecentPayment
import com.deeper.gamedesk.ui.common.ActionTile
import com.deeper.gamedesk.ui.common.Bar
import com.deeper.gamedesk.ui.common.BarChart
import com.deeper.gamedesk.ui.common.CardTone
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.KeyValueRow
import com.deeper.gamedesk.ui.common.ShareBar
import com.deeper.gamedesk.ui.common.StatusPill
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.GDText
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Palette
import com.deeper.gamedesk.ui.theme.Sizes
import com.deeper.gamedesk.ui.theme.Spacing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ARABIC = Locale.forLanguageTag("ar-u-nu-latn")
private val WEEKDAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE", ARABIC)
private val PAID_AT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM • HH:mm", ARABIC)

/** The money of the shop: today's two figures, then the week and the month behind them. */
@Composable
internal fun RevenuePanel(
    summary: HomeSummary,
    insights: HomeInsights,
    symbol: String,
    modifier: Modifier = Modifier,
) {
    fun money(minor: Long) = Formatting.moneyWithSymbol(Money(minor), symbol)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(Brush.verticalGradient(listOf(Palette.HeroTop, Palette.HeroBottom)))
            .padding(Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Column {
            Text(
                text = stringResource(R.string.home_revenue_today),
                style = MaterialTheme.typography.labelLarge,
                color = Palette.HeroTextSoft,
            )
            Text(text = money(summary.revenueTodayMinor), style = GDText.figureHero, color = Palette.HeroText)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            PanelFigure(
                label = stringResource(R.string.home_collected_today),
                value = money(summary.collectedTodayMinor),
                modifier = Modifier.weight(1f),
            )
            if (insights.allowed) {
                PanelFigure(
                    label = stringResource(R.string.home_revenue_month),
                    value = money(insights.monthMinor),
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (insights.allowed && insights.week.any { it.minor > 0 }) {
            Spacer(modifier = Modifier.height(Spacing.xs))
            Text(
                text = stringResource(R.string.home_week_title),
                style = MaterialTheme.typography.labelLarge,
                color = Palette.HeroTextSoft,
            )
            BarChart(
                bars = insights.week.map { day ->
                    val name = WEEKDAY.format(day.date)
                    Bar(day.minor, name, "$name ${money(day.minor)}")
                },
                color = Palette.HeroAccent,
                labelColor = Palette.HeroTextSoft,
                height = 72.dp,
            )
        }
        Text(
            text = stringResource(R.string.home_collected_note),
            style = MaterialTheme.typography.bodySmall,
            color = Palette.HeroTextSoft,
        )
    }
}

@Composable
private fun PanelFigure(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = Palette.HeroTextSoft)
        Text(text = value, style = GDText.figure, color = Palette.HeroText)
    }
}

/** The four places a busy shift jumps to. A destination the person may not open is left out. */
@Composable
internal fun QuickActions(
    onSell: (() -> Unit)?,
    onDevices: (() -> Unit)?,
    onCustomers: (() -> Unit)?,
    onReports: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val actions = listOfNotNull(
        onSell?.let { Triple(Icons.Rounded.ShoppingCart, R.string.home_action_sell, it) },
        onDevices?.let { Triple(Icons.Rounded.SportsEsports, R.string.nav_stations, it) },
        onCustomers?.let { Triple(Icons.Rounded.People, R.string.nav_customers, it) },
        onReports?.let { Triple(Icons.Rounded.BarChart, R.string.nav_reports, it) },
    )
    if (actions.isEmpty()) return
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        actions.forEach { (icon, label, onClick) ->
            ActionTile(icon = icon, label = stringResource(label), onClick = onClick, modifier = Modifier.weight(1f))
        }
    }
}

/** A device nobody is playing on: what it is, what it costs, and the one thing to do with it. */
@Composable
internal fun IdleStationTile(
    card: StationCard,
    symbol: String,
    onStart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = GameDeskTokens.colors
    val scheme = MaterialTheme.colorScheme
    val free = card.state == CardState.AVAILABLE
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = if (free) scheme.surface else Color.Transparent,
        border = BorderStroke(1.dp, tokens.cardBorder),
    ) {
        Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            StatusPill(
                text = stringResource(if (free) R.string.state_available else R.string.state_maintenance),
                color = if (free) tokens.success else tokens.danger,
            )
            Text(
                text = card.station.name,
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.station_number_and_type, card.station.number, card.station.type.label()),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.label_rate_per_hour,
                    Formatting.moneyWithSymbol(Money(card.station.hourlyRateMinor), symbol),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            if (free) {
                GDButton(
                    text = stringResource(R.string.action_start),
                    onClick = onStart,
                    icon = Icons.Rounded.PlayArrow,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Row(
                    modifier = Modifier.height(Sizes.compactButtonHeight),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    Icon(Icons.Rounded.Build, contentDescription = null, tint = tokens.danger, modifier = Modifier.size(Sizes.iconSm))
                    Text(
                        text = stringResource(R.string.station_in_maintenance),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.danger,
                    )
                }
            }
        }
    }
}

@Composable
internal fun LowStockNotice(count: Int, onOpen: (() -> Unit)?, modifier: Modifier = Modifier) {
    val warning = GameDeskTokens.colors.warning
    GDCard(modifier = modifier.fillMaxWidth(), tone = CardTone.OUTLINED, onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Icon(Icons.Rounded.Inventory2, contentDescription = null, tint = warning)
            Text(
                text = stringResource(R.string.home_low_stock, count),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun RecentPaymentsCard(payments: List<RecentPayment>, symbol: String, modifier: Modifier = Modifier) {
    val zone = ZoneId.systemDefault()
    GDCard(modifier = modifier.fillMaxWidth()) {
        Text(text = stringResource(R.string.home_recent_title), style = MaterialTheme.typography.titleMedium)
        payments.forEach { payment ->
            val source = payment.stationName ?: stringResource(R.string.home_recent_sale)
            val who = listOfNotNull(source, payment.customerName?.takeIf { it.isNotBlank() }).joinToString(" • ")
            val whenAndHow = PAID_AT.format(Instant.ofEpochMilli(payment.paidAtWall).atZone(zone)) +
                " • " + payment.method.label()
            Column {
                KeyValueRow(
                    label = who,
                    value = Formatting.moneyWithSymbol(Money(payment.amountMinor), symbol),
                )
                Text(
                    text = whenAndHow,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun BestSellersCard(products: List<ProductSold>, symbol: String, modifier: Modifier = Modifier) {
    val peak = (products.maxOfOrNull { it.quantity } ?: 0).coerceAtLeast(1)
    GDCard(modifier = modifier.fillMaxWidth()) {
        Text(text = stringResource(R.string.home_best_title), style = MaterialTheme.typography.titleMedium)
        products.forEach { product ->
            ShareBar(
                label = product.name,
                value = Formatting.moneyWithSymbol(Money(product.amountMinor), symbol),
                supporting = stringResource(R.string.report_product_line, product.quantity),
                fraction = product.quantity.toFloat() / peak,
                color = GameDeskTokens.colors.chart[1],
            )
        }
    }
}
