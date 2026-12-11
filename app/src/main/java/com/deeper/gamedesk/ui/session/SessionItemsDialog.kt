package com.deeper.gamedesk.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.db.SessionItem
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * Products of one open session. Tapping "add" puts one unit on the bill straight away (fast at
 * the counter); "cancel one" removes the latest unit of that product and returns it to stock.
 * Stateless: the screen supplies live lists, so stock and totals update as things change.
 */
@Composable
fun SessionItemsDialog(
    stationName: String,
    symbol: String,
    products: List<Product>,
    items: List<SessionItem>,
    onAdd: (productId: Long) -> Unit,
    /** Null hides the remove action (no VOID_SALE); the repository enforces it too. */
    onRemove: ((itemId: Long) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val active = items.filter { it.voidedAtWall == null }
    // Same product at the same price counts as one line ("Pepsi x 3").
    val groups = active.groupBy { it.productId to it.unitPriceMinor }.values.toList()
    val total = Money(active.sumOf { it.unitPriceMinor * it.quantity })

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_items_title, stationName)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                Text(stringResource(R.string.label_items_in_bill), style = MaterialTheme.typography.labelLarge)
                if (groups.isEmpty()) {
                    Text(
                        text = stringResource(R.string.items_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                groups.forEach { lines ->
                    val first = lines.first()
                    val quantity = lines.sumOf { it.quantity }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.label_items_line, first.productName, quantity))
                            Text(
                                text = Formatting.moneyWithSymbol(Money(first.unitPriceMinor * quantity), symbol),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (onRemove != null) {
                            TextButton(onClick = { onRemove(lines.last().id) }) {
                                Text(stringResource(R.string.action_remove_item), color = GameDeskTokens.colors.danger)
                            }
                        }
                    }
                }
                if (groups.isNotEmpty()) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.label_items_total), fontWeight = FontWeight.Bold)
                        Text(Formatting.moneyWithSymbol(total, symbol), fontWeight = FontWeight.Bold)
                    }
                }

                HorizontalDivider()

                Text(stringResource(R.string.label_add_products), style = MaterialTheme.typography.labelLarge)
                if (products.isEmpty()) {
                    Text(
                        text = stringResource(R.string.items_no_products),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                products.forEach { product ->
                    val soldOut = product.trackStock && product.stockQty <= 0
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(product.name, fontWeight = FontWeight.Bold)
                            Text(
                                text = Formatting.moneyWithSymbol(Money(product.priceMinor), symbol) +
                                    if (product.trackStock) " • " + stringResource(R.string.label_stock_qty, product.stockQty) else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(enabled = !soldOut, onClick = { onAdd(product.id) }) {
                            Text(stringResource(if (soldOut) R.string.label_sold_out else R.string.action_add_item))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_done)) }
        },
    )
}
