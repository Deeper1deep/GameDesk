package com.deeper.gamedesk.ui.sales

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.StateLabel
import com.deeper.gamedesk.ui.common.isLightSurface
import com.deeper.gamedesk.ui.theme.GDText
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing
import kotlin.math.abs

/** A stable colour for a category, so the same shelf always looks the same across the catalog. */
@Composable
internal fun categoryColor(category: String): Color {
    val palette = GameDeskTokens.colors.chart
    if (category.isBlank()) return GameDeskTokens.colors.accentText
    return palette[abs(category.hashCode()) % palette.size]
}

/**
 * One product of the sales catalog, as a compact tile: the category's colour and initial, the name,
 * the price, and a round add button. Tapping the tile adds one to the cart. A product that is sold
 * out, or whose whole stock is already in the cart, can not be tapped and says why, so the cashier
 * is never allowed to sell what the shelf does not have. No pictures are invented: the initial is
 * drawn from the category and name the shop already entered.
 */
@Composable
internal fun PosProductCard(
    product: Product,
    inCart: Int,
    symbol: String,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = GameDeskTokens.colors
    val scheme = MaterialTheme.colorScheme
    val outOfStock = product.isOutOfStock()
    val allInCart = !outOfStock && inCart >= product.sellableLimit()
    val canAdd = !outOfStock && !allInCart
    val accent = categoryColor(product.category)
    val light = isLightSurface()
    val addLabel = stringResource(R.string.pos_add_to_cart, product.name)
    val selected = inCart > 0

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (canAdd) scheme.surface else scheme.surface.copy(alpha = 0.55f),
        border = when {
            selected -> BorderStroke(1.5.dp, scheme.primary)
            light -> BorderStroke(1.dp, tokens.cardBorder.copy(alpha = 0.55f))
            else -> null
        },
        shadowElevation = if (light && canAdd) 1.dp else 0.dp,
    ) {
        Column(
            modifier = Modifier
                .then(if (canAdd) Modifier.clickable(role = Role.Button, onClick = onAdd) else Modifier)
                .semantics { if (canAdd) contentDescription = addLabel }
                .padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = if (light) 0.14f else 0.22f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = product.name.trim().take(1),
                        style = MaterialTheme.typography.labelLarge,
                        color = accent,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    if (product.category.isNotBlank()) {
                        Text(
                            text = product.category,
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                when {
                    outOfStock -> StateLabel(text = stringResource(R.string.pos_out_of_stock), color = tokens.danger)
                    allInCart -> StateLabel(text = stringResource(R.string.pos_all_in_cart), color = tokens.warning)
                    product.isLowStock() -> StateLabel(text = stringResource(R.string.label_low_stock), color = tokens.warning)
                    product.trackStock -> Text(
                        text = stringResource(R.string.label_stock_qty, product.stockQty),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = product.name,
                style = MaterialTheme.typography.titleSmall,
                color = if (canAdd) scheme.onSurface else scheme.onSurfaceVariant,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(
                    text = Formatting.moneyWithSymbol(Money(product.priceMinor), symbol),
                    style = GDText.figureSmall,
                    color = if (canAdd) tokens.accentText else scheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (selected) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 28.dp)
                            .clip(CircleShape)
                            .background(scheme.primary)
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "×$inCart",
                            style = MaterialTheme.typography.labelLarge,
                            color = scheme.onPrimary,
                        )
                    }
                } else if (canAdd) {
                    Box(
                        modifier = Modifier.size(32.dp).clip(CircleShape).background(scheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = scheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The cart bar of the catalog. It is always there, so the cashier always knows where the sale
 * stands: empty it says so; with items it shows the count and the total and offers the big
 * checkout button. Tapping the left part opens the cart to review or change it.
 */
@Composable
internal fun PosCartBar(
    itemCount: Int,
    totalText: String,
    onOpen: () -> Unit,
    onCheckout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val tokens = GameDeskTokens.colors
    val filled = itemCount > 0
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = if (filled) scheme.surfaceVariant else scheme.surface,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, if (filled) scheme.primary.copy(alpha = 0.5f) else tokens.cardBorder),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .then(if (filled) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(if (filled) scheme.primary else scheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ShoppingCart,
                        contentDescription = null,
                        tint = if (filled) scheme.onPrimary else scheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column {
                    if (filled) {
                        Text(
                            text = stringResource(R.string.pos_cart_summary, itemCount),
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        Text(text = totalText, style = GDText.figure, color = scheme.onSurface, maxLines = 1)
                    } else {
                        Text(
                            text = stringResource(R.string.pos_cart_idle),
                            style = MaterialTheme.typography.titleSmall,
                            color = scheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.pos_cart_idle_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
            GDButton(
                text = stringResource(R.string.pos_checkout),
                onClick = onCheckout,
                enabled = filled,
            )
        }
    }
}
