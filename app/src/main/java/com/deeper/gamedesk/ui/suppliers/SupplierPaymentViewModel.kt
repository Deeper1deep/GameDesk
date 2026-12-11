package com.deeper.gamedesk.ui.suppliers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.CurrencyUtils
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.data.db.SupplierPurchase
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.SupplierPaymentDraft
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

data class SupplierPaymentUiState(
    val supplier: Supplier? = null,
    val balanceMinor: Long = 0,
    val purchases: List<SupplierPurchase> = emptyList(),
    val linkedPurchase: SupplierPurchase? = null,
    val linkedRemainingMinor: Long = 0,
    val loaded: Boolean = false,
)

/**
 * Supplier payment (screen D): amount, method (no pre-selection — the user must
 * choose), and optionally a linked purchase. [purchaseId] fixes the link when
 * the screen was opened from a purchase row; otherwise the user picks a purchase
 * from the outstanding list, or pays generally against the supplier balance.
 */
class SupplierPaymentViewModel(
    container: AppContainer,
    private val supplierId: Long,
    private val purchaseId: Long?,
) : ViewModel() {
    private val repo = container.suppliers

    private val busy = MutableStateFlow(false)
    private val messages = Channel<UiMessage>(Channel.BUFFERED)

    val messagesFlow: Flow<UiMessage> = messages.receiveAsFlow()
    val isBusy: StateFlow<Boolean> = busy

    /** The purchase the user picked in the general flow; null means a general payment. */
    val selectedPurchaseId = MutableStateFlow<Long?>(null)

    val uiState: StateFlow<SupplierPaymentUiState> =
        combine(
            repo.observeById(supplierId),
            repo.observeTotals(supplierId),
            repo.observePurchases(supplierId),
            selectedPurchaseId,
        ) { supplier, totals, purchases, selectedId ->
            val linkedId = purchaseId ?: selectedId
            val linked = linkedId?.let { id -> purchases.firstOrNull { it.id == id } }
            // paidAmount is the running total paid against the purchase, so the
            // remaining balance is total minus paidAmount — linked payments are
            // already inside paidAmount and must not be subtracted again.
            val linkedRemaining = linked?.let { it.totalAmount - it.paidAmount } ?: 0L
            SupplierPaymentUiState(
                supplier = supplier,
                balanceMinor = totals.totalPurchases - totals.totalPayments,
                purchases = purchases,
                linkedPurchase = linked,
                linkedRemainingMinor = linkedRemaining,
                loaded = true,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SupplierPaymentUiState())

    val amountText = MutableStateFlow("")
    val method = MutableStateFlow<PaymentMethod?>(null)
    val notes = MutableStateFlow("")
    val showConfirm = MutableStateFlow(false)
    val confirmAmountMinor = MutableStateFlow(0L)

    /** The date this payment will be recorded with — now, read-only (no date picker exists in the app). */
    val nowWall: Long = container.time.wallMillis()

    fun selectPurchase(id: Long?) {
        selectedPurchaseId.value = id
    }

    fun setMethod(value: PaymentMethod) {
        method.value = value
    }

    /** Validates the payment and opens the confirmation dialog (F). */
    fun requestSave() {
        val state = uiState.value
        val amount = CurrencyUtils.parseToMinor(amountText.value.trim())
        when {
            amount == null || amount <= 0 -> sendMessage(R.string.err_payment_amount)
            method.value == null -> sendMessage(R.string.err_payment_no_method)
            state.supplier == null -> sendMessage(R.string.err_not_found)
            state.balanceMinor <= 0 -> sendMessage(R.string.err_payment_no_balance)
            state.linkedPurchase != null && amount > state.linkedRemainingMinor ->
                sendMessage(R.string.err_payment_exceeds_balance)
            state.linkedPurchase == null && amount > state.balanceMinor ->
                sendMessage(R.string.err_payment_exceeds_balance)
            else -> {
                confirmAmountMinor.value = amount
                showConfirm.value = true
            }
        }
    }

    fun cancelConfirm() {
        showConfirm.value = false
    }

    /** Records the payment. The busy guard drops a second tap while this runs. */
    fun confirm(onSaved: () -> Unit) {
        guarded {
            val method = method.value ?: return@guarded
            val outcome = repo.recordPayment(
                SupplierPaymentDraft(
                    supplierId = supplierId,
                    purchaseId = uiState.value.linkedPurchase?.id,
                    amountMinor = confirmAmountMinor.value,
                    method = method,
                    notes = notes.value.ifBlank { null },
                ),
            )
            showConfirm.value = false
            when (outcome) {
                is Outcome.Ok -> {
                    messages.send(UiMessage(R.string.msg_supplier_payment_saved))
                    onSaved()
                }
                is Outcome.Fail -> messages.send(UiMessage(outcome.reason.messageRes()))
            }
        }
    }

    private fun sendMessage(resId: Int) {
        viewModelScope.launch { messages.send(UiMessage(resId)) }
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
}
