package com.deeper.gamedesk.ui.suppliers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.CurrencyUtils
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.Spacing

/** Supplier payment (screen D): amount, method, and an optional linked purchase. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SupplierPaymentScreen(
    supplierId: Long,
    purchaseId: Long?,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    viewModel: SupplierPaymentViewModel =
        appViewModel(key = "supplier-payment-$supplierId-${purchaseId ?: "general"}") {
            SupplierPaymentViewModel(it, supplierId, purchaseId)
        },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val amountText by viewModel.amountText.collectAsStateWithLifecycle()
    val method by viewModel.method.collectAsStateWithLifecycle()
    val notes by viewModel.notes.collectAsStateWithLifecycle()
    val showConfirm by viewModel.showConfirm.collectAsStateWithLifecycle()
    val confirmAmount by viewModel.confirmAmountMinor.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messagesFlow.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }

    // Outstanding balance per purchase. paidAmount is the running total paid
    // against the purchase, so the remaining balance is total minus paidAmount.
    val outstandingByPurchase = remember(state.purchases) {
        state.purchases.associate { purchase ->
            purchase.id to (purchase.totalAmount - purchase.paidAmount)
        }
    }
    val outstandingPurchases = state.purchases.filter { (outstandingByPurchase[it.id] ?: 0) > 0 }
    val selectedPurchaseId = viewModel.selectedPurchaseId.collectAsStateWithLifecycle().value

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = Spacing.lg,
                end = Spacing.lg,
                bottom = Spacing.lg,
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_previous),
                        )
                    }
                    Text(
                        text = stringResource(R.string.supplier_payment_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            item {
                GDCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = state.supplier?.name.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.label_outstanding_amount),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = CurrencyUtils.format(state.balanceMinor),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.field_date),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = Formatting.dateTime(viewModel.nowWall),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            val linkedPurchase = state.linkedPurchase
            if (linkedPurchase != null) {
                item {
                    GDCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.label_payment_linked),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = Formatting.dateTime(linkedPurchase.purchaseDate),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(
                                R.string.label_purchase_remaining,
                                CurrencyUtils.format(state.linkedRemainingMinor),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (purchaseId == null && outstandingPurchases.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.label_payment_linked),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                item {
                    GDCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.selectPurchase(null) },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = selectedPurchaseId == null,
                                onClick = { viewModel.selectPurchase(null) },
                            )
                            Text(
                                text = stringResource(R.string.label_payment_general),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                items(outstandingPurchases, key = { it.id }) { purchase ->
                    GDCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.selectPurchase(purchase.id) },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = selectedPurchaseId == purchase.id,
                                onClick = { viewModel.selectPurchase(purchase.id) },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = Formatting.dateTime(purchase.purchaseDate),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.label_purchase_remaining,
                                        CurrencyUtils.format(outstandingByPurchase[purchase.id] ?: 0),
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { viewModel.amountText.value = it },
                    label = { Text(stringResource(R.string.field_payment_amount)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Text(
                    text = stringResource(R.string.field_payment_method),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    modifier = Modifier.padding(top = Spacing.sm),
                ) {
                    for (paymentMethod in PaymentMethod.entries) {
                        FilterChip(
                            selected = method == paymentMethod,
                            onClick = { viewModel.setMethod(paymentMethod) },
                            label = { Text(text = paymentMethod.label()) },
                        )
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = notes,
                    onValueChange = { viewModel.notes.value = it },
                    label = { Text(stringResource(R.string.field_notes)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                GDButton(
                    text = stringResource(R.string.action_save_supplier_payment),
                    onClick = { viewModel.requestSave() },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
    }

    if (showConfirm) {
        PaymentConfirmDialog(
            amountMinor = confirmAmount,
            supplierName = state.supplier?.name.orEmpty(),
            onConfirm = { viewModel.confirm(onSaved) },
            onDismiss = { viewModel.cancelConfirm() },
        )
    }
}

