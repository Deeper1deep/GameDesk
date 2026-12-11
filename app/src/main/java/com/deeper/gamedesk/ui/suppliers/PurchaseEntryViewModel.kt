package com.deeper.gamedesk.ui.suppliers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.CurrencyUtils
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PurchaseDraft
import com.deeper.gamedesk.data.repo.PurchaseLineInput
import com.deeper.gamedesk.ui.common.UiMessage
import com.deeper.gamedesk.ui.common.messageRes
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One purchase line the user entered: product, quantity, unit cost, computed line total. */
data class PurchaseLine(
    val productId: Long,
    val productName: String,
    val quantity: Int,
    val unitCostMinor: Long,
    val lineTotalMinor: Long,
)

/**
 * Purchase entry (screen C): lines, the amount paid now (default method CASH),
 * and the total, which is always computed from the lines — never user-entered.
 */
class PurchaseEntryViewModel(container: AppContainer, private val supplierId: Long) : ViewModel() {
    private val repo = container.suppliers

    private val busy = MutableStateFlow(false)
    private val messages = Channel<UiMessage>(Channel.BUFFERED)

    val messagesFlow: Flow<UiMessage> = messages.receiveAsFlow()
    val isBusy: StateFlow<Boolean> = busy

    val supplier: StateFlow<Supplier?> = repo.observeById(supplierId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val products: StateFlow<List<Product>> = container.products.observeActive()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val lines = MutableStateFlow<List<PurchaseLine>>(emptyList())
    val linesFlow: StateFlow<List<PurchaseLine>> = lines

    /** The purchase total, or null when the line totals overflow a Long. */
    val totalMinor: StateFlow<Long?> = lines.map { rows ->
        runCatching {
            rows.fold(0L) { acc, line -> Math.addExact(acc, line.lineTotalMinor) }
        }.getOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    val paidText = MutableStateFlow("")
    val paidMethod = MutableStateFlow(PaymentMethod.CASH)
    val notes = MutableStateFlow("")

    /** The date this purchase will be recorded with — now, read-only (no date picker exists in the app). */
    val nowWall: Long = container.time.wallMillis()

    /** The paid amount, or null when the field does not parse. Empty means zero. */
    fun paidMinor(): Long? {
        val text = paidText.value.trim()
        if (text.isEmpty()) return 0L
        return CurrencyUtils.parseToMinor(text)
    }

    /**
     * Adds one line. Each dialog add is its own row, even for a product already
     * listed — the same product at two costs in one purchase is two batches, and
     * merging them would silently drop that distinction.
     */
    fun addLine(product: Product, quantity: Int, unitCostMinor: Long): Boolean {
        val lineTotal = runCatching { (Money(unitCostMinor) * quantity).minor }.getOrNull()
            ?: return false
        lines.value = lines.value + PurchaseLine(product.id, product.name, quantity, unitCostMinor, lineTotal)
        return true
    }

    fun removeLine(index: Int) {
        lines.value = lines.value.filterIndexed { i, _ -> i != index }
    }

    fun save(onSaved: () -> Unit) {
        guarded {
            val rows = lines.value
            if (rows.isEmpty()) {
                messages.send(UiMessage(R.string.err_purchase_no_items))
                return@guarded
            }
            val total = totalMinor.value ?: run {
                messages.send(UiMessage(R.string.err_purchase_bad_price))
                return@guarded
            }
            val paid = paidMinor() ?: run {
                messages.send(UiMessage(R.string.err_purchase_bad_price))
                return@guarded
            }
            if (paid > total) {
                messages.send(UiMessage(R.string.err_purchase_paid_exceeds_total))
                return@guarded
            }
            val outcome = repo.createPurchase(
                PurchaseDraft(
                    supplierId = supplierId,
                    items = rows.map { PurchaseLineInput(it.productId, it.quantity, it.unitCostMinor) },
                    paidMinor = paid,
                    paidMethod = if (paid > 0) paidMethod.value else null,
                    notes = notes.value.ifBlank { null },
                ),
            )
            when (outcome) {
                is Outcome.Ok -> {
                    messages.send(UiMessage(R.string.msg_purchase_saved))
                    onSaved()
                }
                is Outcome.Fail -> messages.send(UiMessage(outcome.reason.messageRes()))
            }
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
}
