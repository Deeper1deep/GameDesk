package com.deeper.gamedesk.ui.sales

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.ui.common.CardTone
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.StatusPill
import com.deeper.gamedesk.ui.theme.GDText
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Sizes
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * One product of the sales catalog. Tapping it adds one to the cart. A product that is sold out,
 * or whose whole stock is already in the cart, can not be tapped and says why, so the cashier is
 * never allowed to sell what the shelf does not have.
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

    GDCard(
        modifier = modifier.fillMaxWidth(),
        tone = if (canAdd) CardTone.SURFACE else CardTone.OUTLINED,
        onClick = if (canAdd) onAdd else null,
        contentPadding = Spacing.md,
        spacing = Spacing.xs,
    ) {
        Text(
            text = product.name,
            style = MaterialTheme.typography.titleMedium,
            color = if (canAdd) scheme.onSurface else scheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (product.category.isNotBlank()) {
            Text(
                text = product.category,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = Formatting.moneyWithSymbol(Money(product.priceMinor), symbol),
            style = GDText.figureSmall,
            color = if (canAdd) tokens.accentText else scheme.onSurfaceVariant,
        )
        when {
            outOfStock -> StatusPill(text = stringResource(R.string.pos_out_of_stock), color = tokens.danger)
            allInCart -> StatusPill(text = stringResource(R.string.pos_all_in_cart), color = tokens.warning)
            product.isLowStock() -> StatusPill(text = stringResource(R.string.label_low_stock), color = tokens.warning)
            product.trackStock -> Text(
                text = stringResource(R.string.label_stock_qty, product.stockQty),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        if (inCart > 0) {
            Text(
                text = stringResource(R.string.pos_in_cart, inCart),
                style = MaterialTheme.typography.labelLarge,
                color = tokens.accentText,
            )
        }
    }
}

/** The bar that stays at the bottom of the catalog while the cart has something in it. */
@Composable
internal fun PosCartBar(
    itemCount: Int,
    subtotalText: String,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GDCard(
        modifier = modifier.fillMaxWidth(),
        tone = CardTone.LIVE,
        onClick = onOpen,
        contentPadding = Spacing.md,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Icon(
                imageVector = Icons.Rounded.ShoppingCart,
                contentDescription = null,
                tint = GameDeskTokens.colors.accentText,
                modifier = Modifier.size(Sizes.iconMd),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.pos_cart_summary, itemCount),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(text = subtotalText, style = GDText.figureSmall, color = MaterialTheme.colorScheme.onSurface)
            }
            GDButton(text = stringResource(R.string.pos_view_cart), onClick = onOpen, compact = true)
        }
    }
}
