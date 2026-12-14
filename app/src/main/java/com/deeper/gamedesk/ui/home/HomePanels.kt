package com.deeper.gamedesk.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.ProductSold
import com.deeper.gamedesk.data.db.RecentPayment
import com.deeper.gamedesk.ui.common.DeltaChip
import com.deeper.gamedesk.ui.common.DeviceGlyphTile
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.ListPanel
import com.deeper.gamedesk.ui.common.PanelDivider
import com.deeper.gamedesk.ui.common.ShareBar
import com.deeper.gamedesk.ui.common.StateLabel
import com.deeper.gamedesk.ui.common.TintedIcon
import com.deeper.gamedesk.ui.common.TrendChart
import com.deeper.gamedesk.ui.common.changeAgainstAverage
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.GDText
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Palette
import com.deeper.gamedesk.ui.theme.Spacing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ARABIC = Locale.forLanguageTag("ar-u-nu-latn")
private val WEEKDAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE", ARABIC)
private val PAID_AT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM • HH:mm", ARABIC)

/**
 * The money of the shop, art-directed as one deep panel: today's revenue as the single big figure
 * with how it compares to the days before, the week as a line, the two supporting figures, and the
 * four shortcuts a busy shift needs built into the bottom edge of the same surface.
 * Revenue and collected stay two separately labelled figures and are never added together.
 */
@Composable
internal fun RevenuePanel(
    summary: HomeSummary,
    insights: HomeInsights,
    symbol: String,
    onSell: (() -> Unit)?,
    onDevices: (() -> Unit)?,
    onCustomers: (() -> Unit)?,
    onReports: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    fun money(minor: Long) = Formatting.moneyWithSymbol(Money(minor), symbol)
    val week = insights.week
    val showWeek = insights.allowed && week.size >= 2 && week.any { it.minor > 0 }
    val change = if (insights.allowed && week.size >= 2) {
        changeAgainstAverage(week.last().minor, week.dropLast(1).map { it.minor })
    } else {
        null
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(Brush.verticalGradient(listOf(Palette.HeroTop, Palette.HeroBottom)))
            .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.home_revenue_today),
                    style = MaterialTheme.typography.labelLarge,
                    color = Palette.HeroTextSoft,
                )
                Text(text = money(summary.revenueTodayMinor), style = GDText.figureHero, color = Palette.HeroText, maxLines = 1)
            }
            if (change != null) {
                Column(horizontalAlignment = Alignment.End) {
                    DeltaChip(percent = change, onDark = true)
                    Text(
                        text = stringResource(R.string.home_vs_average),
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.HeroTextSoft,
                        textAlign = TextAlign.End,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
        if (showWeek) {
            TrendChart(
                values = week.map { it.minor },
                labels = week.map { WEEKDAY.format(it.date) },
                color = Palette.HeroAccent,
                labelColor = Palette.HeroTextSoft,
                spoken = week.joinToString("، ") { "${WEEKDAY.format(it.date)} ${money(it.minor)}" },
                height = 64.dp,
            )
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
        Text(
            text = stringResource(R.string.home_collected_note),
            style = MaterialTheme.typography.labelSmall,
            color = Palette.HeroTextSoft,
        )
        HeroActions(onSell, onDevices, onCustomers, onReports)
    }
}

@Composable
private fun PanelFigure(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = Palette.HeroTextSoft)
        Text(text = value, style = GDText.figure, color = Palette.HeroText, maxLines = 1)
    }
}

/** The shortcuts of a busy shift, as translucent round buttons on the bottom edge of the money panel. */
@Composable
private fun HeroActions(
    onSell: (() -> Unit)?,
    onDevices: (() -> Unit)?,
    onCustomers: (() -> Unit)?,
    onReports: (() -> Unit)?,
) {
    val actions = listOfNotNull(
        onSell?.let { Triple(Icons.Rounded.ShoppingCart, R.string.home_action_sell, it) },
        onDevices?.let { Triple(Icons.Rounded.SportsEsports, R.string.nav_stations, it) },
        onCustomers?.let { Triple(Icons.Rounded.People, R.string.nav_customers, it) },
        onReports?.let { Triple(Icons.Rounded.BarChart, R.string.nav_reports, it) },
    )
    if (actions.isEmpty()) return
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        actions.forEach { (icon, label, onClick) ->
            HeroAction(icon = icon, label = stringResource(label), onClick = onClick, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun HeroAction(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(vertical = Spacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = Palette.HeroText, modifier = Modifier.size(20.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = Palette.HeroText,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PanelTitle(text: String, trailing: String? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.md, bottom = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Text(text = trailing, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Devices nobody is playing on: one panel, one row each, with the one thing to do with them. */
@Composable
internal fun IdleDevicesPanel(
    cards: List<StationCard>,
    symbol: String,
    onStart: (StationCard) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (cards.isEmpty()) return
    ListPanel(modifier = modifier) {
        PanelTitle(text = stringResource(R.string.home_idle_title), trailing = cards.size.toString())
        cards.forEachIndexed { index, card ->
            if (index > 0) PanelDivider()
            IdleDeviceRow(card = card, symbol = symbol, onStart = { onStart(card) })
        }
    }
}

@Composable
private fun IdleDeviceRow(card: StationCard, symbol: String, onStart: () -> Unit) {
    val tokens = GameDeskTokens.colors
    val scheme = MaterialTheme.colorScheme
    val free = card.state == CardState.AVAILABLE
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        DeviceGlyphTile(type = card.station.type, tint = if (free) tokens.success else tokens.danger)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = card.station.name,
                style = MaterialTheme.typography.titleSmall,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = card.station.type.label() + " • " + stringResource(
                    R.string.label_rate_per_hour,
                    Formatting.moneyWithSymbol(Money(card.station.hourlyRateMinor), symbol),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (free) {
            GDButton(
                text = stringResource(R.string.action_start),
                onClick = onStart,
                icon = Icons.Rounded.PlayArrow,
                compact = true,
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Icon(Icons.Rounded.Build, contentDescription = null, tint = tokens.danger, modifier = Modifier.size(16.dp))
                StateLabel(text = stringResource(R.string.state_maintenance), color = tokens.danger)
            }
        }
    }
}

@Composable
internal fun LowStockNotice(count: Int, onOpen: (() -> Unit)?, modifier: Modifier = Modifier) {
    val warning = GameDeskTokens.colors.warning
    val tap = if (onOpen != null) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(warning.copy(alpha = 0.12f))
            .then(tap)
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Icon(Icons.Rounded.Inventory2, contentDescription = null, tint = warning, modifier = Modifier.size(20.dp))
        Text(
            text = stringResource(R.string.home_low_stock, count),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

/** The latest payments as a quiet list: method icon, who and when, and the amount. */
@Composable
internal fun RecentPaymentsCard(payments: List<RecentPayment>, symbol: String, modifier: Modifier = Modifier) {
    val zone = ZoneId.systemDefault()
    val tokens = GameDeskTokens.colors
    ListPanel(modifier = modifier) {
        PanelTitle(text = stringResource(R.string.home_recent_title))
        payments.forEachIndexed { index, payment ->
            if (index > 0) PanelDivider()
            val source = payment.stationName ?: stringResource(R.string.home_recent_sale)
            val who = listOfNotNull(source, payment.customerName?.takeIf { it.isNotBlank() }).joinToString(" • ")
            val whenAndHow = PAID_AT.format(Instant.ofEpochMilli(payment.paidAtWall).atZone(zone)) +
                " • " + payment.method.label()
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                TintedIcon(
                    icon = if (payment.method == PaymentMethod.CASH) Icons.Rounded.Payments else Icons.Rounded.CreditCard,
                    tint = tokens.success,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = who,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = whenAndHow,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = Formatting.moneyWithSymbol(Money(payment.amountMinor), symbol),
                    style = GDText.figureSmall,
                    maxLines = 1,
                )
            }
        }
    }
}

/** The month's best sellers, ranked, each with its share of the leader. */
@Composable
internal fun BestSellersCard(products: List<ProductSold>, symbol: String, modifier: Modifier = Modifier) {
    val peak = (products.maxOfOrNull { it.quantity } ?: 0).coerceAtLeast(1)
    ListPanel(modifier = modifier) {
        PanelTitle(text = stringResource(R.string.home_best_title))
        Column(
            modifier = Modifier.padding(start = Spacing.md, end = Spacing.md, bottom = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            products.forEachIndexed { index, product ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = (index + 1).toString(),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    ShareBar(
                        label = product.name,
                        value = Formatting.moneyWithSymbol(Money(product.amountMinor), symbol),
                        supporting = stringResource(R.string.report_product_line, product.quantity),
                        fraction = product.quantity.toFloat() / peak,
                        color = GameDeskTokens.colors.chart[1],
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
