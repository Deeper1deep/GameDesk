package com.deeper.gamedesk.ui.sales

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Product
import java.util.UUID

/** The most of one product a single sale may hold. The repository enforces the same limit. */
const val POS_MAX_QUANTITY = 999

/** How many units of this product one sale may hold: its stock when tracked, else the sale limit. */
fun Product.sellableLimit(): Int =
    if (trackStock) minOf(POS_MAX_QUANTITY, stockQty.coerceAtLeast(0)) else POS_MAX_QUANTITY

fun Product.isOutOfStock(): Boolean = trackStock && stockQty <= 0

/** Still in stock, but at or under the shop's own low-stock threshold. */
fun Product.isLowStock(): Boolean = trackStock && stockQty > 0 && stockQty <= lowStockThreshold

/** What is in the cart: product id to quantity, in the order the products were first added. */
typealias CartQuantities = Map<Long, Int>

/** Sets the quantity of [product]. It never exceeds the stock, and zero or less removes the line. */
fun CartQuantities.withQuantity(product: Product, quantity: Int): CartQuantities {
    val limited = quantity.coerceAtMost(product.sellableLimit())
    val result = LinkedHashMap(this)
    if (limited <= 0) result.remove(product.id) else result[product.id] = limited
    return result
}

fun CartQuantities.withAdded(product: Product): CartQuantities =
    withQuantity(product, (this[product.id] ?: 0) + 1)

fun CartQuantities.withoutProduct(productId: Long): CartQuantities {
    val result = LinkedHashMap(this)
    result.remove(productId)
    return result
}

data class CartLine(val product: Product, val quantity: Int) {
    val total: Money get() = Money(product.priceMinor) * quantity
}

/**
 * The cart as lines, from the live list of sellable products. A product that was hidden or deleted
 * since it was added drops out, and a quantity is cut back to what the stock now allows. The
 * repository checks everything again when the sale is made.
 */
fun cartLines(products: List<Product>, quantities: CartQuantities): List<CartLine> {
    val byId = products.associateBy { it.id }
    return quantities.mapNotNull { (id, quantity) ->
        val product = byId[id] ?: return@mapNotNull null
        val limited = quantity.coerceAtMost(product.sellableLimit())
        if (limited <= 0) null else CartLine(product, limited)
    }
}

fun List<CartLine>.subtotal(): Money = fold(Money.ZERO) { sum, line -> sum + line.total }

fun List<CartLine>.itemCount(): Int = sumOf { it.quantity }

/** The products to show for the search text and category: in-stock ones first, then by name. */
fun List<Product>.forSale(query: String, category: String?): List<Product> {
    val text = query.trim()
    return filter { product ->
        (category == null || product.category.trim() == category) &&
            (
                text.isEmpty() ||
                    product.name.contains(text, ignoreCase = true) ||
                    product.category.contains(text, ignoreCase = true)
                )
    }.sortedWith(compareBy<Product> { it.isOutOfStock() }.thenBy { it.name.lowercase() })
}

fun List<Product>.categoriesForSale(): List<String> =
    map { it.category.trim() }.filter { it.isNotEmpty() }.distinct().sorted()

/** How much of the bill is collected now. */
enum class PaymentPlan { FULL, PARTIAL, LATER }

enum class CheckoutProblem { EMPTY_CART, BAD_DISCOUNT, DISCOUNT_TOO_BIG, BAD_AMOUNT, AMOUNT_TOO_BIG }

/** The numbers of a checkout, worked out from what was typed. [problems] is empty when it can be sold. */
data class CheckoutQuote(
    val subtotal: Money,
    val discount: Money,
    val total: Money,
    /** What is collected now; zero when the whole amount stays as debt. */
    val paid: Money,
    /** What is left unpaid: the debt. */
    val remaining: Money,
    val problems: Set<CheckoutProblem>,
) {
    val valid: Boolean get() = problems.isEmpty()
}

/**
 * Same rules as the repository's sell(): a discount is optional, whole pounds, and never more than
 * the subtotal; a part payment is above zero and below the total; paying in full collects the
 * total; paying later collects nothing and leaves the whole total as debt.
 */
fun quoteCheckout(
    subtotal: Money,
    discountText: String,
    plan: PaymentPlan,
    amountText: String,
    canDiscount: Boolean,
): CheckoutQuote {
    val problems = mutableSetOf<CheckoutProblem>()
    if (!subtotal.isPositive) problems += CheckoutProblem.EMPTY_CART

    var discount = Money.ZERO
    if (canDiscount && discountText.isNotBlank()) {
        val parsed = Money.parseWholeMajor(discountText)
        when {
            parsed == null -> problems += CheckoutProblem.BAD_DISCOUNT
            parsed > subtotal -> problems += CheckoutProblem.DISCOUNT_TOO_BIG
            else -> discount = parsed
        }
    }
    val total = subtotal - discount

    var paid = Money.ZERO
    when (plan) {
        PaymentPlan.FULL -> paid = total
        PaymentPlan.LATER -> paid = Money.ZERO
        PaymentPlan.PARTIAL -> {
            val parsed = Money.parseWholeMajor(amountText)
            when {
                parsed == null || !parsed.isPositive -> problems += CheckoutProblem.BAD_AMOUNT
                parsed >= total -> problems += CheckoutProblem.AMOUNT_TOO_BIG
                else -> paid = parsed
            }
        }
    }
    return CheckoutQuote(subtotal, discount, total, paid, total - paid, problems)
}

/** What the view model needs to make the sale. [payment] is null when nothing is collected now. */
data class CheckoutRequest(
    val discount: Money,
    val payment: Money?,
    val method: PaymentMethod,
    val reference: String,
    val customerName: String,
    val customerId: Long?,
)

fun CheckoutQuote.toRequest(
    method: PaymentMethod,
    reference: String,
    customerName: String,
    customerId: Long?,
): CheckoutRequest = CheckoutRequest(
    discount = discount,
    payment = paid.takeIf { it.isPositive },
    method = method,
    reference = reference,
    customerName = customerName,
    customerId = customerId,
)

/**
 * The two idempotency keys of one sale attempt: one for the sale, one for its payment. They are
 * made once and reused for every retry of the same sale, so a repeated tap or a retry after a
 * failure can never record a second sale; a new pair is made only after a sale really succeeded.
 */
data class SaleKeys(val sale: String, val payment: String)

fun newSaleKeys(generate: () -> String = { UUID.randomUUID().toString() }): SaleKeys =
    SaleKeys(sale = generate(), payment = generate())
