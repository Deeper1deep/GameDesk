package com.deeper.gamedesk.ui.products

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

private fun plain(minor: Long): String = Formatting.money(Money(minor)).replace(",", "")

/**
 * Add (product == null) or edit a product. The starting quantity is only asked for when adding:
 * afterwards the quantity changes through sales and "adjust stock", so each change has a reason.
 */
@Composable
fun ProductEditDialog(
    product: Product?,
    onSave: (ProductDraft) -> Unit,
    onToggleActive: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(product?.name ?: "") }
    var category by remember { mutableStateOf(product?.category ?: "") }
    var priceText by remember { mutableStateOf(product?.let { plain(it.priceMinor) } ?: "") }
    var costText by remember { mutableStateOf(product?.costMinor?.let { plain(it) } ?: "") }
    var stockText by remember { mutableStateOf("0") }
    var lowText by remember { mutableStateOf((product?.lowStockThreshold ?: 0).toString()) }
    var track by remember { mutableStateOf(product?.trackStock ?: true) }

    val price = Money.parseWholeMajor(priceText)
    val cost = if (costText.isBlank()) null else Money.parseWholeMajor(costText)
    val costValid = costText.isBlank() || cost != null
    val stock = stockText.trim().toIntOrNull()
    val low = lowText.trim().toIntOrNull()
    val stockValid = product != null || (stock != null && stock >= 0)
    val lowValid = low != null && low >= 0
    val valid = name.isNotBlank() && price != null && price.isPositive && costValid && stockValid && lowValid

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (product == null) R.string.dialog_product_add else R.string.dialog_product_edit))
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.field_product_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it },
                    label = { Text(stringResource(R.string.field_product_category)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = priceText,
                    onValueChange = { priceText = it },
                    label = { Text(stringResource(R.string.field_product_price)) },
                    isError = price == null || !price.isPositive,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = costText,
                    onValueChange = { costText = it },
                    label = { Text(stringResource(R.string.field_product_cost)) },
                    isError = !costValid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(stringResource(R.string.field_track_stock))
                    Switch(checked = track, onCheckedChange = { track = it })
                }
                if (track) {
                    if (product == null) {
                        OutlinedTextField(
                            value = stockText,
                            onValueChange = { stockText = it },
                            label = { Text(stringResource(R.string.field_product_stock)) },
                            isError = !stockValid,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    OutlinedTextField(
                        value = lowText,
                        onValueChange = { lowText = it },
                        label = { Text(stringResource(R.string.field_product_low_stock)) },
                        isError = !lowValid,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (onToggleActive != null && product != null) {
                    TextButton(onClick = onToggleActive) {
                        Text(
                            text = stringResource(
                                if (product.active) R.string.action_hide_product else R.string.action_show_product,
                            ),
                            color = if (product.active) GameDeskTokens.colors.danger else MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    if (price != null && low != null) {
                        onSave(
                            ProductDraft(
                                name = name,
                                category = category,
                                priceMinor = price.minor,
                                costMinor = cost?.minor,
                                stockQty = stock ?: 0,
                                lowStockThreshold = low,
                                trackStock = track,
                            ),
                        )
                    }
                },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** Add stock (a purchase) or remove it (loss, count correction). The quantity cannot go below zero. */
@Composable
fun StockDialog(
    product: Product,
    onConfirm: (delta: Int, note: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var adding by remember { mutableStateOf(true) }
    var amountText by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }

    val amount = amountText.trim().toIntOrNull()
    val valid = amount != null && amount > 0 && (adding || amount <= product.stockQty)
    val after = if (amount != null && amount > 0) {
        product.stockQty + if (adding) amount else -amount
    } else {
        product.stockQty
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_stock_title, product.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                Text(
                    text = stringResource(R.string.label_stock_qty, product.stockQty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ChoiceRow(
                    options = listOf(true, false),
                    selected = adding,
                    label = {
                        stringResource(if (it) R.string.stock_mode_add else R.string.stock_mode_remove)
                    },
                    onSelect = { adding = it },
                )
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text(stringResource(R.string.field_stock_amount)) },
                    isError = amountText.isNotBlank() && !valid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.field_stock_note)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.label_stock_after, after),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = { amount?.let { onConfirm(if (adding) it else -it, note) } },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
