package com.deeper.gamedesk.ui.suppliers

import com.deeper.gamedesk.ui.common.PageColumn
import com.deeper.gamedesk.ui.common.BackHeader
import com.deeper.gamedesk.ui.common.LoadingState
import com.deeper.gamedesk.ui.common.Monogram
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.Spacing

private enum class DetailsDialog { EDIT, ARCHIVE }

/** One supplier's details: identity, balance, actions, purchase and payment history. */
@Composable
fun SupplierDetailsScreen(
    supplierId: Long,
    onBack: () -> Unit,
    onNewPurchase: () -> Unit,
    onNewPayment: (purchaseId: Long?) -> Unit,
    viewModel: SupplierDetailsViewModel = appViewModel(key = "supplier-details-$supplierId") {
        SupplierDetailsViewModel(it, supplierId)
    },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messagesFlow.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }
    var dialog by remember { mutableStateOf<DetailsDialog?>(null) }
    val supplier = state.supplier

    PageColumn(snackbar = snackbar) {
        item { BackHeader(title = stringResource(R.string.supplier_details_title), onBack = onBack) }
        if (!state.loaded) {
            item { LoadingState() }
        } else if (supplier == null) {
            item {
                Text(
                    text = stringResource(R.string.supplier_not_found),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        } else {
            item {
                GDCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                    ) {
                        Monogram(supplier.name)
                        Text(text = supplier.name, style = MaterialTheme.typography.titleLarge)
                    }
                    supplier.phone?.let { phone ->
                        Text(
                            text = phone,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    supplier.address?.let { address ->
                        Text(
                            text = address,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    supplier.notes?.let { notes ->
                        Text(
                            text = notes,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (supplier.isArchived) {
                        Text(
                            text = stringResource(R.string.label_supplier_archived),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                SupplierBalanceCard(
                    totalPurchasesMinor = state.totalPurchasesMinor,
                    totalPaymentsMinor = state.totalPaymentsMinor,
                )
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    // The two money actions lead; edit and archive are secondary and quieter.
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        GDButton(
                            text = stringResource(R.string.action_record_purchase),
                            onClick = onNewPurchase,
                            compact = true,
                            modifier = Modifier.weight(1f),
                        )
                        GDButton(
                            text = stringResource(R.string.action_record_supplier_payment),
                            onClick = { onNewPayment(null) },
                            compact = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        GDButton(
                            text = stringResource(R.string.action_edit_supplier),
                            onClick = { dialog = DetailsDialog.EDIT },
                            style = GDButtonStyle.SECONDARY,
                            compact = true,
                            modifier = Modifier.weight(1f),
                        )
                        if (!supplier.isArchived) {
                            GDButton(
                                text = stringResource(R.string.action_archive_supplier),
                                onClick = { dialog = DetailsDialog.ARCHIVE },
                                style = GDButtonStyle.DANGER_TONAL,
                                compact = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
            item {
                Text(
                    text = stringResource(R.string.label_supplier_purchase_history),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = Spacing.md),
                )
            }
            if (state.purchases.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.suppliers_no_purchases),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else {
                items(state.purchases, key = { "purchase-${it.id}" }) { purchase ->
                    PurchaseHistoryItem(
                        purchase = purchase,
                        itemCount = state.itemCounts[purchase.id] ?: 0,
                        // Archiving hides a supplier; it does not forgive the debt.
                        onPayClick = { onNewPayment(purchase.id) },
                    )
                }
            }
            item {
                Text(
                    text = stringResource(R.string.label_supplier_payment_history),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = Spacing.md),
                )
            }
            if (state.payments.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.suppliers_no_payments),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else {
                items(state.payments, key = { "payment-${it.id}" }) { payment ->
                    PaymentHistoryItem(
                        payment = payment,
                        linkedPurchaseDate = payment.purchaseId?.let { id ->
                            state.purchases.firstOrNull { it.id == id }?.purchaseDate
                        },
                    )
                }
            }
        }
    }

    when (dialog) {
        null -> Unit
        DetailsDialog.EDIT -> supplier?.let { current ->
            SupplierEditDialog(
                supplier = current,
                onSave = { draft -> viewModel.update(draft) { dialog = null } },
                onArchive = { dialog = DetailsDialog.ARCHIVE },
                onDismiss = { dialog = null },
            )
        }
        DetailsDialog.ARCHIVE -> supplier?.let { current ->
            ArchiveSupplierDialog(
                supplier = current,
                onConfirm = { viewModel.archive { dialog = null; onBack() } },
                onDismiss = { dialog = null },
            )
        }
    }
}

