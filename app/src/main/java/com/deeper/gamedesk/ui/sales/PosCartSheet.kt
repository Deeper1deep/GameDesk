package com.deeper.gamedesk.ui.sales

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.ui.common.AppConfirmDialog
import com.deeper.gamedesk.ui.common.AppSheet
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDTextField
import com.deeper.gamedesk.ui.common.KeyValueRow
import com.deeper.gamedesk.ui.theme.GDText
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Sizes
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * The cart: every line with its quantity controls, then the subtotal, the discount (only for staff
 * who may give one) and the final total. All the numbers come from [quote], which PosLogic worked
 * out; this sheet only draws them.
 */
@Composable
internal fun PosCartSheet(
    lines: List<CartLine>,
    symbol: String,
    canDiscount: Boolean,
    discountText: String,
    onDiscountChange: (String) -> Unit,
    quote: CheckoutQuote,
    onQuantity: (Product, Int) -> Unit,
    onRemove: (Long) -> Unit,
    onClear: () -> Unit,
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
) {
    var confirmClear by remember { mutableStateOf(false) }
    val tokens = GameDeskTokens.colors

    AppSheet(
        title = stringResource(R.string.pos_cart_title),
        subtitle = stringResource(R.string.pos_cart_pieces, lines.itemCount()),
        onDismiss = onDismiss,
        primaryLabel = stringResource(R.string.pos_continue),
        onPrimary = onContinue,
        primaryEnabled = lines.isNotEmpty() && quote.valid,
        secondaryLabel = stringResource(R.string.pos_add_more),
    ) {
        if (lines.isEmpty()) {
            EmptyState(
                icon = Icons.Rounded.ShoppingCart,
                title = stringResource(R.string.pos_cart_empty_title),
                message = stringResource(R.string.pos_cart_empty_message),
            )
        } else {
            lines.forEach { line ->
                CartLineRow(line = line, symbol = symbol, onQuantity = onQuantity, onRemove = onRemove)
                HorizontalDivider(color = tokens.cardBorder)
            }
            KeyValueRow(
                label = stringResource(R.string.pos_subtotal),
                value = Formatting.moneyWithSymbol(quote.subtotal, symbol),
            )
            if (canDiscount) {
                val discountError = when {
                    CheckoutProblem.BAD_DISCOUNT in quote.problems -> stringResource(R.string.pos_err_discount_bad)
                    CheckoutProblem.DISCOUNT_TOO_BIG in quote.problems -> stringResource(R.string.pos_err_discount_big)
                    else -> null
                }
                GDTextField(
                    value = discountText,
                    onValueChange = onDiscountChange,
                    label = stringResource(R.string.field_discount),
                    error = discountError,
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                    suffix = symbol,
                )
                if (quote.discount.isPositive) {
                    KeyValueRow(
                        label = stringResource(R.string.receipt_discount),
                        value = Formatting.moneyWithSymbol(quote.discount, symbol),
                    )
                }
            }
            KeyValueRow(
                label = stringResource(R.string.label_total),
                value = Formatting.moneyWithSymbol(quote.total, symbol),
                emphasized = true,
            )
            TextButton(
                onClick = { confirmClear = true },
                modifier = Modifier.heightIn(min = Sizes.minTouchTarget),
            ) {
                Text(
                    text = stringResource(R.string.pos_clear_cart),
                    style = MaterialTheme.typography.titleSmall,
                    color = tokens.danger,
                )
            }
        }
    }

    if (confirmClear) {
        AppConfirmDialog(
            title = stringResource(R.string.pos_clear_title),
            message = stringResource(R.string.pos_clear_message),
            confirmLabel = stringResource(R.string.pos_clear_confirm),
            onConfirm = {
                confirmClear = false
                onClear()
            },
            onDismiss = { confirmClear = false },
            destructive = true,
        )
    }
}

@Composable
private fun CartLineRow(
    line: CartLine,
    symbol: String,
    onQuantity: (Product, Int) -> Unit,
    onRemove: (Long) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val product = line.product
    val limit = product.sellableLimit()
    val atLimit = product.trackStock && line.quantity >= limit

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = product.name, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                Text(
                    text = Formatting.moneyWithSymbol(Money(product.priceMinor), symbol),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            Text(
                text = Formatting.moneyWithSymbol(line.total, symbol),
                style = GDText.figureSmall,
                color = scheme.onSurface,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onQuantity(product, line.quantity - 1) }) {
                Icon(imageVector = Icons.Rounded.Remove, contentDescription = stringResource(R.string.pos_decrease))
            }
            Text(
                text = line.quantity.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = Sizes.minTouchTarget),
            )
            IconButton(
                onClick = { onQuantity(product, line.quantity + 1) },
                enabled = line.quantity < limit,
            ) {
                Icon(imageVector = Icons.Rounded.Add, contentDescription = stringResource(R.string.pos_increase))
            }
            if (atLimit) {
                Text(
                    text = stringResource(R.string.pos_at_limit),
                    style = MaterialTheme.typography.bodySmall,
                    color = GameDeskTokens.colors.warning,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            IconButton(onClick = { onRemove(product.id) }) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = stringResource(R.string.pos_remove_item, product.name),
                    tint = GameDeskTokens.colors.danger,
                )
            }
        }
    }
}
