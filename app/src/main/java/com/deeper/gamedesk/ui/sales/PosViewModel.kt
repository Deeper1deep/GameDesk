package com.deeper.gamedesk.ui.sales

import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.db.enabledMethods
import com.deeper.gamedesk.data.repo.CompletedSale
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.SaleLine
import com.deeper.gamedesk.data.repo.SalePaymentInput
import com.deeper.gamedesk.receipt.ReceiptModel
import com.deeper.gamedesk.ui.common.ActionViewModel
import com.deeper.gamedesk.ui.common.messageRes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

data class PosUiState(
    /** Active products only: hidden products can not be sold. */
    val products: List<Product> = emptyList(),
    val customers: List<Customer> = emptyList(),
    /** The payment methods the shop turned on in its settings. */
    val methods: List<PaymentMethod> = listOf(PaymentMethod.CASH),
    val currencySymbol: String = "",
    val shopName: String = "",
    val logoUri: String? = null,
    /** Presentation gate; SalesRepository enforces APPLY_DISCOUNT itself. */
    val canDiscount: Boolean = false,
    val cart: CartQuantities = emptyMap(),
    /** True while a sale is being recorded: the checkout button is held and shows a spinner. */
    val processing: Boolean = false,
)

/** A sale the repository confirmed. [receipt] is null only if the saved sale could not be read back. */
data class CompletedCheckout(
    val saleId: Long,
    val total: Money,
    val paid: Money,
    val remaining: Money,
    val receipt: ReceiptModel?,
)

/**
 * Direct selling (no play session). It adds no billing or stock rules of its own: the cart is only
 * a list of product ids and quantities, and the sale is recorded by SalesRepository.sell(), which
 * takes stock atomically, applies the discount rules and the payment, and answers a repeated sale
 * with the same idempotency key by returning the first one.
 */
class PosViewModel(private val container: AppContainer) : ActionViewModel() {

    private val cart = MutableStateFlow<CartQuantities>(emptyMap())
    private val processing = MutableStateFlow(false)

    private val _error = MutableStateFlow<Int?>(null)

    /** The reason the last attempt was refused (a string resource), shown inside the checkout. */
    val error: StateFlow<Int?> = _error.asStateFlow()

    private val _completed = MutableStateFlow<CompletedCheckout?>(null)

    /** Set only after the repository confirmed the sale; shown as the receipt until dismissed. */
    val completed: StateFlow<CompletedCheckout?> = _completed.asStateFlow()

    // Made once per sale and reused by every retry of it. Replaced only after a confirmed sale.
    private var keys: SaleKeys = newSaleKeys()

    private val base: Flow<PosUiState> = combine(
        container.products.observeActive(),
        container.customers.observeActive(),
        container.settings.observe(),
        container.auth.state,
        cart,
    ) { products, customers, settings, auth, quantities ->
        PosUiState(
            products = products,
            customers = customers,
            methods = settings.enabledMethods(),
            currencySymbol = settings.currencySymbol,
            shopName = settings.shopName,
            logoUri = settings.logoUri,
            canDiscount = auth.can(AppPermission.APPLY_DISCOUNT),
            cart = quantities,
        )
    }

    val state: StateFlow<PosUiState> = combine(base, processing) { loaded, busy ->
        loaded.copy(processing = busy)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PosUiState())

    fun add(product: Product) {
        _error.value = null
        cart.update { it.withAdded(product) }
    }

    fun setQuantity(product: Product, quantity: Int) {
        _error.value = null
        cart.update { it.withQuantity(product, quantity) }
    }

    fun remove(productId: Long) {
        _error.value = null
        cart.update { it.withoutProduct(productId) }
    }

    fun clearCart() {
        _error.value = null
        cart.value = emptyMap()
    }

    fun clearError() {
        _error.value = null
    }

    fun dismissCompleted() {
        _completed.value = null
    }

    /**
     * Records the sale. Repeated taps are ignored while one is running, and the same keys are sent
     * on every retry. The cart is emptied, and the sale reported as done, only when the repository
     * answers Ok; a refusal leaves the cart as it was and puts the reason in [error].
     * [shopName] is the name printed on the receipt.
     */
    fun checkout(request: CheckoutRequest, shopName: String) {
        val current = state.value
        val lines = cartLines(current.products, current.cart)
        if (lines.isEmpty()) return
        guarded {
            processing.value = true
            _error.value = null
            try {
                val payment = request.payment?.takeIf { it.isPositive }?.let { amount ->
                    SalePaymentInput(
                        amount = amount,
                        method = request.method,
                        reference = request.reference.trim().ifEmpty { null },
                        idempotencyKey = keys.payment,
                    )
                }
                val outcome = container.sales.sell(
                    lines = lines.map { SaleLine(it.product.id, it.quantity) },
                    customerName = request.customerName.trim().ifEmpty { null },
                    discount = request.discount,
                    payment = payment,
                    idempotencyKey = keys.sale,
                    customerId = request.customerId,
                )
                when (outcome) {
                    is Outcome.Ok -> complete(outcome.value, shopName)
                    is Outcome.Fail -> _error.value = outcome.reason.messageRes()
                }
            } finally {
                processing.value = false
            }
        }
    }

    private suspend fun complete(sale: CompletedSale, shopName: String) {
        val record = container.sales.get(sale.saleId)
        val items = container.sales.itemsOf(sale.saleId)
        val payments = container.payments.paymentsForSale(sale.saleId)
        val points = record?.customerId?.let { container.customers.get(it)?.points }
        val receipt = if (record != null && items.any { it.quantity > 0 }) {
            ReceiptModel.fromSale(record, items, payments, shopName, points)
        } else {
            null
        }
        cart.value = emptyMap()
        keys = newSaleKeys()
        _completed.value = CompletedCheckout(
            saleId = sale.saleId,
            total = sale.total,
            paid = sale.paid,
            remaining = sale.total - sale.paid,
            receipt = receipt,
        )
    }
}
