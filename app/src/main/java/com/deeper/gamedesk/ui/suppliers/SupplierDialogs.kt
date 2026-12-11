package com.deeper.gamedesk.ui.suppliers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.CurrencyUtils
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.data.repo.SupplierDraft
import com.deeper.gamedesk.ui.common.Formatting

/**
 * Dialogs for suppliers: add/edit (A), archive confirmation (B), one purchase
 * line (E), and payment confirmation (F). The prompt's dialog texts are used
 * verbatim.
 */
@Composable
fun SupplierEditDialog(
    supplier: Supplier?,
    onSave: (SupplierDraft) -> Unit,
    onArchive: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(supplier?.name.orEmpty()) }
    var phone by remember { mutableStateOf(supplier?.phone.orEmpty()) }
    var address by remember { mutableStateOf(supplier?.address.orEmpty()) }
    var notes by remember { mutableStateOf(supplier?.notes.orEmpty()) }
    val nameValid = name.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    if (supplier == null) R.string.dialog_supplier_add else R.string.dialog_supplier_edit,
                ),
            )
        },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(text = stringResource(R.string.field_supplier_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text(text = stringResource(R.string.field_supplier_phone)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text(text = stringResource(R.string.field_supplier_address)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text(text = stringResource(R.string.field_supplier_notes)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = nameValid,
                onClick = {
                    onSave(
                        SupplierDraft(
                            name = name,
                            phone = phone,
                            address = address,
                            notes = notes,
                        ),
                    )
                },
            ) {
                Text(
                    text = stringResource(
                        if (supplier == null) R.string.action_save else R.string.action_save_changes,
                    ),
                )
            }
        },
        dismissButton = {
            Row {
                if (onArchive != null) {
                    TextButton(onClick = onArchive) {
                        Text(
                            text = stringResource(R.string.action_archive),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        },
    )
}

@Composable
fun ArchiveSupplierDialog(
    supplier: Supplier,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.dialog_supplier_archive)) },
        text = { Text(text = stringResource(R.string.dialog_supplier_archive_message)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.action_archive),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.action_cancel))
            }
        },
    )
}

/** One purchase line (dialog E): pick a product, enter quantity and unit cost. */
@Composable
fun PurchaseItemDialog(
    products: List<Product>,
    onAdd: (product: Product, quantity: Int, unitCostMinor: Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Product?>(null) }
    var quantityText by remember { mutableStateOf("") }
    var unitCostText by remember { mutableStateOf("") }

    val quantity = quantityText.toIntOrNull()?.takeIf { it in 1..999 }
    val unitCost = CurrencyUtils.parseToMinor(unitCostText)?.takeIf { it >= 0 }
    val lineTotal = if (quantity != null && unitCost != null) {
        runCatching { (Money(unitCost) * quantity).minor }.getOrNull()
    } else {
        null
    }
    val matches = remember(query, products) {
        val q = query.trim()
        if (q.isEmpty()) products else products.filter { it.name.contains(q, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.dialog_purchase_item_add)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it; selected = null },
                    label = { Text(text = stringResource(R.string.product_pick_search_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.field_choose_product),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (matches.isEmpty()) {
                    Text(
                        text = stringResource(R.string.product_pick_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 200.dp)) {
                        items(matches, key = { it.id }) { product ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selected = product }
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = product.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (selected?.id == product.id) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                Text(
                                    text = Formatting.money(Money(product.priceMinor)),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = quantityText,
                    onValueChange = { quantityText = it },
                    label = { Text(text = stringResource(R.string.field_quantity)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (quantityText.isNotBlank() && quantity == null) {
                    Text(
                        text = stringResource(R.string.err_purchase_quantity),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = unitCostText,
                    onValueChange = { unitCostText = it },
                    label = { Text(text = stringResource(R.string.field_unit_cost)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (lineTotal != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            R.string.label_line_total,
                            CurrencyUtils.format(lineTotal),
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selected != null && quantity != null && unitCost != null && lineTotal != null,
                onClick = { onAdd(selected!!, quantity!!, unitCost!!) },
            ) {
                Text(text = stringResource(R.string.action_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.action_cancel))
            }
        },
    )
}

/** Payment confirmation (dialog F): amount and supplier name, confirm or back. */
@Composable
fun PaymentConfirmDialog(
    amountMinor: Long,
    supplierName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.dialog_payment_confirm)) },
        text = {
            Text(
                text = stringResource(
                    R.string.dialog_payment_confirm_message,
                    CurrencyUtils.format(amountMinor),
                    supplierName,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(R.string.action_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.action_back))
            }
        },
    )
}
