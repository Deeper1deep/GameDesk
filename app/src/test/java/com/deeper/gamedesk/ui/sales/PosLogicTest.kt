package com.deeper.gamedesk.ui.sales

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Product
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PosLogicTest {

    private fun product(
        id: Long,
        name: String,
        category: String = "Drinks",
        priceMajor: Long = 10,
        stock: Int = 5,
        low: Int = 2,
        track: Boolean = true,
    ) = Product(
        id = id,
        name = name,
        category = category,
        priceMinor = priceMajor * 100,
        stockQty = stock,
        lowStockThreshold = low,
        trackStock = track,
    )

    private fun pounds(value: Long) = Money.ofMajor(value)

    // ---- stock limits -------------------------------------------------------------------------

    @Test
    fun aTrackedProductCanNotGoPastItsStock() {
        val cola = product(1, "Cola", stock = 3)
        var cart: CartQuantities = emptyMap()
        repeat(5) { cart = cart.withAdded(cola) }
        assertEquals(3, cart[1L])
        assertEquals(3, cart.withQuantity(cola, 50)[1L])
    }

    @Test
    fun anOutOfStockProductCanNotBeAdded() {
        val gone = product(1, "Gone", stock = 0)
        assertTrue(gone.isOutOfStock())
        assertTrue(emptyMap<Long, Int>().withAdded(gone).isEmpty())
    }

    @Test
    fun anUntrackedProductIsLimitedOnlyByTheSaleMaximum() {
        val service = product(1, "Service", stock = 0, track = false)
        assertFalse(service.isOutOfStock())
        assertEquals(POS_MAX_QUANTITY, service.sellableLimit())
        assertEquals(POS_MAX_QUANTITY, emptyMap<Long, Int>().withQuantity(service, 5_000)[1L])
    }

    @Test
    fun lowStockMeansInStockButAtOrUnderTheThreshold() {
        assertTrue(product(1, "A", stock = 2, low = 2).isLowStock())
        assertFalse(product(1, "A", stock = 3, low = 2).isLowStock())
        assertFalse(product(1, "A", stock = 0, low = 2).isLowStock())
        assertFalse(product(1, "A", stock = 1, low = 2, track = false).isLowStock())
    }

    // ---- quantities ---------------------------------------------------------------------------

    @Test
    fun settingZeroOrLessRemovesTheLine() {
        val cola = product(1, "Cola")
        val cart = emptyMap<Long, Int>().withQuantity(cola, 2)
        assertEquals(2, cart[1L])
        assertTrue(cart.withQuantity(cola, 0).isEmpty())
        assertTrue(cart.withQuantity(cola, -4).isEmpty())
        assertTrue(cart.withoutProduct(1L).isEmpty())
    }

    @Test
    fun addingKeepsTheOrderOfFirstAdd() {
        val a = product(1, "A")
        val b = product(2, "B")
        val cart = emptyMap<Long, Int>().withAdded(b).withAdded(a).withAdded(b)
        assertEquals(listOf(2L, 1L), cart.keys.toList())
        assertEquals(2, cart[2L])
    }

    @Test
    fun theOriginalCartIsNeverChanged() {
        val cola = product(1, "Cola")
        val before: CartQuantities = mapOf(1L to 1)
        before.withAdded(cola)
        assertEquals(mapOf(1L to 1), before)
    }

    // ---- cart lines ---------------------------------------------------------------------------

    @Test
    fun linesDropHiddenProductsAndCutQuantitiesToTheStockNow() {
        val cola = product(1, "Cola", stock = 2)
        val chips = product(2, "Chips", stock = 10)
        // Product 3 is no longer in the list of sellable products.
        val lines = cartLines(listOf(cola, chips), linkedMapOf(1L to 6, 3L to 1, 2L to 4))
        assertEquals(listOf(1L, 2L), lines.map { it.product.id })
        assertEquals(listOf(2, 4), lines.map { it.quantity })
    }

    @Test
    fun linesWhoseStockRanOutDisappear() {
        val sold = product(1, "Sold", stock = 0)
        assertTrue(cartLines(listOf(sold), mapOf(1L to 2)).isEmpty())
    }

    @Test
    fun subtotalAndItemCountAddUpEveryLine() {
        val a = product(1, "A", priceMajor = 10)
        val b = product(2, "B", priceMajor = 25)
        val lines = listOf(CartLine(a, 3), CartLine(b, 2))
        assertEquals(pounds(80), lines.subtotal())
        assertEquals(5, lines.itemCount())
    }

    // ---- catalog ------------------------------------------------------------------------------

    @Test
    fun searchMatchesNameOrCategoryIgnoringCase() {
        val list = listOf(product(1, "Cola", "Drinks"), product(2, "Chips", "Snacks"), product(3, "Cocoa", "Drinks"))
        assertEquals(listOf(3L, 1L), list.forSale("co", null).map { it.id })
        assertEquals(listOf(2L), list.forSale("SNACK", null).map { it.id })
        assertTrue(list.forSale("zzz", null).isEmpty())
    }

    @Test
    fun categoryFilterKeepsOnlyThatCategory() {
        val list = listOf(product(1, "Cola", "Drinks"), product(2, "Chips", "Snacks"))
        assertEquals(listOf(2L), list.forSale("", "Snacks").map { it.id })
        assertEquals(listOf("Drinks", "Snacks"), list.categoriesForSale())
    }

    @Test
    fun inStockProductsComeBeforeSoldOutOnes() {
        val list = listOf(product(1, "Aaa", stock = 0), product(2, "Zzz", stock = 4), product(3, "Mmm", stock = 4))
        assertEquals(listOf(3L, 2L, 1L), list.forSale("", null).map { it.id })
    }

    // ---- checkout quote -----------------------------------------------------------------------

    @Test
    fun payingInFullCollectsTheTotalAndLeavesNoDebt() {
        val quote = quoteCheckout(pounds(100), "", PaymentPlan.FULL, "", canDiscount = true)
        assertTrue(quote.valid)
        assertEquals(pounds(100), quote.total)
        assertEquals(pounds(100), quote.paid)
        assertEquals(Money.ZERO, quote.remaining)
    }

    @Test
    fun aDiscountLowersTheTotalBeforePayment() {
        val quote = quoteCheckout(pounds(100), "15", PaymentPlan.FULL, "", canDiscount = true)
        assertTrue(quote.valid)
        assertEquals(pounds(15), quote.discount)
        assertEquals(pounds(85), quote.total)
        assertEquals(pounds(85), quote.paid)
    }

    @Test
    fun aDiscountIsIgnoredWhenTheStaffMemberMayNotGiveOne() {
        val quote = quoteCheckout(pounds(100), "15", PaymentPlan.FULL, "", canDiscount = false)
        assertTrue(quote.valid)
        assertEquals(Money.ZERO, quote.discount)
        assertEquals(pounds(100), quote.total)
    }

    @Test
    fun aBadOrOversizedDiscountIsAProblem() {
        assertTrue(CheckoutProblem.BAD_DISCOUNT in quoteCheckout(pounds(100), "abc", PaymentPlan.FULL, "", true).problems)
        assertTrue(CheckoutProblem.DISCOUNT_TOO_BIG in quoteCheckout(pounds(100), "101", PaymentPlan.FULL, "", true).problems)
        // A discount equal to the subtotal is allowed: the sale is free.
        val free = quoteCheckout(pounds(100), "100", PaymentPlan.FULL, "", true)
        assertTrue(free.valid)
        assertEquals(Money.ZERO, free.total)
    }

    @Test
    fun aPartPaymentLeavesTheRestAsDebt() {
        val quote = quoteCheckout(pounds(100), "", PaymentPlan.PARTIAL, "40", canDiscount = true)
        assertTrue(quote.valid)
        assertEquals(pounds(40), quote.paid)
        assertEquals(pounds(60), quote.remaining)
    }

    @Test
    fun aPartPaymentMustBeAboveZeroAndBelowTheTotal() {
        assertTrue(CheckoutProblem.BAD_AMOUNT in quoteCheckout(pounds(100), "", PaymentPlan.PARTIAL, "", true).problems)
        assertTrue(CheckoutProblem.BAD_AMOUNT in quoteCheckout(pounds(100), "", PaymentPlan.PARTIAL, "0", true).problems)
        assertTrue(CheckoutProblem.BAD_AMOUNT in quoteCheckout(pounds(100), "", PaymentPlan.PARTIAL, "abc", true).problems)
        assertTrue(CheckoutProblem.AMOUNT_TOO_BIG in quoteCheckout(pounds(100), "", PaymentPlan.PARTIAL, "100", true).problems)
        assertTrue(CheckoutProblem.AMOUNT_TOO_BIG in quoteCheckout(pounds(100), "", PaymentPlan.PARTIAL, "150", true).problems)
    }

    @Test
    fun aPartPaymentIsMeasuredAgainstTheTotalAfterTheDiscount() {
        val quote = quoteCheckout(pounds(100), "30", PaymentPlan.PARTIAL, "70", canDiscount = true)
        assertTrue(CheckoutProblem.AMOUNT_TOO_BIG in quote.problems)
        assertTrue(quoteCheckout(pounds(100), "30", PaymentPlan.PARTIAL, "69", canDiscount = true).valid)
    }

    @Test
    fun payingLaterCollectsNothingAndTheWholeTotalIsDebt() {
        val quote = quoteCheckout(pounds(100), "10", PaymentPlan.LATER, "999", canDiscount = true)
        assertTrue(quote.valid)
        assertEquals(Money.ZERO, quote.paid)
        assertEquals(pounds(90), quote.remaining)
        assertNull(quote.toRequest(PaymentMethod.CASH, "", "", null).payment)
    }

    @Test
    fun anEmptyCartCanNotBeSold() {
        assertTrue(CheckoutProblem.EMPTY_CART in quoteCheckout(Money.ZERO, "", PaymentPlan.FULL, "", true).problems)
    }

    @Test
    fun theRequestCarriesOnlyAPositivePayment() {
        val request = quoteCheckout(pounds(100), "", PaymentPlan.PARTIAL, "40", true)
            .toRequest(PaymentMethod.WALLET, "ref-1", "Sara", 7L)
        assertEquals(pounds(40), request.payment)
        assertEquals(PaymentMethod.WALLET, request.method)
        assertEquals(7L, request.customerId)
        val free = quoteCheckout(pounds(100), "100", PaymentPlan.FULL, "", true).toRequest(PaymentMethod.CASH, "", "", null)
        assertNull(free.payment)
    }

    // ---- idempotency keys ---------------------------------------------------------------------

    @Test
    fun aSaleGetsTwoDifferentNonBlankKeys() {
        val keys = newSaleKeys()
        assertTrue(keys.sale.isNotBlank())
        assertTrue(keys.payment.isNotBlank())
        assertNotEquals(keys.sale, keys.payment)
    }

    @Test
    fun everyNewSaleGetsFreshKeys() {
        assertNotEquals(newSaleKeys(), newSaleKeys())
    }

    @Test
    fun keysComeFromTheGivenGenerator() {
        var next = 0
        val keys = newSaleKeys { "k${next++}" }
        assertEquals("k0", keys.sale)
        assertEquals("k1", keys.payment)
    }
}
