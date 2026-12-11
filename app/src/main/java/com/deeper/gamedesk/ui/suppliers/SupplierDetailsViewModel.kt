package com.deeper.gamedesk.ui.suppliers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.data.db.SupplierPayment
import com.deeper.gamedesk.data.db.SupplierPurchase
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.SupplierDraft
import com.deeper.gamedesk.ui.common.UiMessage
import com.deeper.gamedesk.ui.common.messageRes
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SupplierDetailsUiState(
    val supplier: Supplier? = null,
    val totalPurchasesMinor: Long = 0,
    val totalPaymentsMinor: Long = 0,
    val purchases: List<SupplierPurchase> = emptyList(),
    val payments: List<SupplierPayment> = emptyList(),
    val itemCounts: Map<Long, Int> = emptyMap(),
    val loaded: Boolean = false,
) {
    val balanceMinor: Long get() = totalPurchasesMinor - totalPaymentsMinor
}

/** One supplier's details: identity, balance card, purchase and payment history. */
class SupplierDetailsViewModel(container: AppContainer, private val supplierId: Long) : ViewModel() {
    private val repo = container.suppliers

    private val busy = MutableStateFlow(false)
    private val messages = Channel<UiMessage>(Channel.BUFFERED)

    val messagesFlow: Flow<UiMessage> = messages.receiveAsFlow()
    val isBusy: StateFlow<Boolean> = busy

    val uiState: StateFlow<SupplierDetailsUiState> =
        combine(
            repo.observeById(supplierId),
            repo.observeTotals(supplierId),
            repo.observePurchases(supplierId),
            repo.observePayments(supplierId),
            repo.itemCounts(),
        ) { supplier, totals, purchases, payments, counts ->
            SupplierDetailsUiState(
                supplier = supplier,
                totalPurchasesMinor = totals.totalPurchases,
                totalPaymentsMinor = totals.totalPayments,
                purchases = purchases,
                payments = payments,
                itemCounts = counts,
                loaded = true,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SupplierDetailsUiState())

    fun update(draft: SupplierDraft, onDone: () -> Unit) {
        guarded {
            handle(repo.update(supplierId, draft)) { onDone() }
        }
    }

    fun archive(onDone: () -> Unit) {
        guarded {
            handle(repo.archive(supplierId)) { onDone() }
        }
    }

    private fun guarded(block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                busy.value = false
            }
        }
    }

    private suspend fun handle(outcome: Outcome<*>, onSuccess: (() -> Unit)? = null) {
        when (outcome) {
            is Outcome.Ok -> onSuccess?.invoke()
            is Outcome.Fail -> messages.send(UiMessage(outcome.reason.messageRes()))
        }
    }
}
