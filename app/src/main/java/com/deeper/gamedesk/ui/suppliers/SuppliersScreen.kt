package com.deeper.gamedesk.ui.suppliers

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

private enum class SupplierMode { LIST, DETAILS, PURCHASE, PAYMENT }

/** The SUPPLIERS tab: list, details, purchase entry, and payment — state-driven, like the rest of the app. */
@Composable
fun SuppliersScreen() {
    var mode by rememberSaveable { mutableStateOf(SupplierMode.LIST) }
    var supplierId by rememberSaveable { mutableStateOf<Long?>(null) }
    var purchaseId by rememberSaveable { mutableStateOf<Long?>(null) }

    // Back walks up one step inside the tab instead of leaving it.
    BackHandler(enabled = mode != SupplierMode.LIST) {
        mode = if (mode == SupplierMode.DETAILS) SupplierMode.LIST else SupplierMode.DETAILS
    }

    when (mode) {
        SupplierMode.LIST -> SupplierListScreen(
            onOpen = { supplier ->
                supplierId = supplier.id
                mode = SupplierMode.DETAILS
            },
        )
        SupplierMode.DETAILS -> {
            val id = supplierId
            if (id != null) {
                SupplierDetailsScreen(
                    supplierId = id,
                    onBack = { mode = SupplierMode.LIST },
                    onNewPurchase = { mode = SupplierMode.PURCHASE },
                    onNewPayment = { linkedPurchaseId ->
                        purchaseId = linkedPurchaseId
                        mode = SupplierMode.PAYMENT
                    },
                )
            }
        }
        SupplierMode.PURCHASE -> {
            val id = supplierId
            if (id != null) {
                PurchaseEntryScreen(
                    supplierId = id,
                    onBack = { mode = SupplierMode.DETAILS },
                    onSaved = { mode = SupplierMode.DETAILS },
                )
            }
        }
        SupplierMode.PAYMENT -> {
            val id = supplierId
            if (id != null) {
                SupplierPaymentScreen(
                    supplierId = id,
                    purchaseId = purchaseId,
                    onBack = { mode = SupplierMode.DETAILS },
                    onSaved = { mode = SupplierMode.DETAILS },
                )
            }
        }
    }
}
