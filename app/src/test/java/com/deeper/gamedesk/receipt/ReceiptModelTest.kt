package com.deeper.gamedesk.receipt

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.data.db.Payment
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Sale
import com.deeper.gamedesk.data.db.SaleItem
import com.deeper.gamedesk.data.db.Session
import com.deeper.gamedesk.data.db.SessionItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReceiptModelTest {

    private fun finishedSession(
        totalMinor: Long? = 5600L,
        discountMinor: Long = 500L,
        customerName: String? = "أحمد",
    ) = Session(
        id = 7L,
        stationId = 3L,
        customerName = customerName,
        status = SessionStatus.COMPLETED,
        hourlyRateMinor = 3000L,
        roundingPolicy = RoundingPolicy.PER_MINUTE_NEAREST,
        minimumChargeMinor = 0L,
        plannedMillis = 3_600_000L,
        startedAtWall = 1_000L,
        accumulatedMillis = 5_400_000L,
        endedAtWall = 2_000L,
        playChargeMinor = 4500L,
        discountMinor = discountMinor,
        totalMinor = totalMinor,
    )

    private fun sessionItems() = listOf(
        SessionItem(sessionId = 7L, productId = 1L, productName = "بيبسي", unitPriceMinor = 1500L, quantity = 2, addedAtWall = 1500L),
        SessionItem(sessionId = 7L, productId = 2L, productName = "شيبسي", unitPriceMinor = 1000L, quantity = 1, addedAtWall = 1600L),
    )

    private fun cashPayment(tipMinor: Long = 500L, paidAtWall: Long = 3000L) = Payment(
        sessionId = 7L,
        amountMinor = 6000L,
        tipMinor = tipMinor,
        method = PaymentMethod.CASH,
        paidAtWall = paidAtWall,
        idempotencyKey = "k1",
    )

    @Test
    fun sessionReceiptMapsPlayItemsDiscountTipTotalAndMethod() {
        val receipt = ReceiptModel.fromSession(
            session = finishedSession(),
            stationName = "PS5-1",
            items = sessionItems(),
            payments = listOf(cashPayment()),
            playLabel = "وقت اللعب 01:30:00",
            shopName = "محل الألعاب",
        )

        assertEquals(ReceiptKind.SESSION, receipt.kind)
        assertEquals("PS5-1", receipt.reference)
        assertEquals("محل الألعاب", receipt.shopName)
        assertEquals(2_000L, receipt.dateTimeMillis)
        assertEquals("أحمد", receipt.customerName)
        assertEquals(
            listOf(
                ReceiptLine("وقت اللعب 01:30:00", 1, Money(4500L)),
                ReceiptLine("بيبسي", 2, Money(3000L)),
                ReceiptLine("شيبسي", 1, Money(1000L)),
            ),
            receipt.lines,
        )
        assertEquals(Money(8500L), receipt.subtotal)
        assertEquals(Money(500L), receipt.discount)
        assertEquals(Money(500L), receipt.tip)
        assertEquals(Money(5600L), receipt.total)
        assertEquals(PaymentMethod.CASH, receipt.paymentMethod)
    }

    @Test
    fun sessionReceiptIgnoresVoidedPayments() {
        val voided = cashPayment(tipMinor = 999L, paidAtWall = 4000L).copy(
            method = PaymentMethod.CARD,
            voidedAtWall = 5000L,
            idempotencyKey = "k2",
        )
        val receipt = ReceiptModel.fromSession(
            session = finishedSession(),
            stationName = "PS5-1",
            items = sessionItems(),
            payments = listOf(voided, cashPayment()),
            playLabel = "وقت اللعب 01:30:00",
            shopName = "محل الألعاب",
        )

        assertEquals(Money(500L), receipt.tip)
        assertEquals(PaymentMethod.CASH, receipt.paymentMethod)
    }

    @Test
    fun sessionReceiptWithoutPaymentsHasNoMethodAndNoTip() {
        val receipt = ReceiptModel.fromSession(
            session = finishedSession(),
            stationName = "PS5-1",
            items = sessionItems(),
            payments = emptyList(),
            playLabel = "وقت اللعب 01:30:00",
            shopName = "محل الألعاب",
        )

        assertNull(receipt.paymentMethod)
        assertEquals(Money.ZERO, receipt.tip)
    }

    @Test
    fun sessionReceiptDropsVoidedAndZeroQuantityLines() {
        val items = sessionItems() + listOf(
            SessionItem(sessionId = 7L, productId = 3L, productName = "ملغي", unitPriceMinor = 2000L, quantity = 1, addedAtWall = 1700L, voidedAtWall = 1800L),
            SessionItem(sessionId = 7L, productId = 4L, productName = "صفر", unitPriceMinor = 2000L, quantity = 0, addedAtWall = 1700L),
        )
        val receipt = ReceiptModel.fromSession(
            session = finishedSession(),
            stationName = "PS5-1",
            items = items,
            payments = emptyList(),
            playLabel = "وقت اللعب 01:30:00",
            shopName = "محل الألعاب",
        )

        assertEquals(listOf("وقت اللعب 01:30:00", "بيبسي", "شيبسي"), receipt.lines.map { it.label })
        assertEquals(Money(8500L), receipt.subtotal)
    }

    @Test
    fun sessionReceiptFallsBackToComputedTotalWhenStoredTotalIsMissing() {
        val receipt = ReceiptModel.fromSession(
            session = finishedSession(totalMinor = null),
            stationName = "PS5-1",
            items = sessionItems(),
            payments = emptyList(),
            playLabel = "وقت اللعب 01:30:00",
            shopName = "محل الألعاب",
        )

        assertEquals(Money(8000L), receipt.total)
    }

    @Test
    fun saleReceiptMapsLinesDiscountAndTotal() {
        val sale = Sale(id = 11L, createdAtWall = 2000L, customerName = "منى", discountMinor = 200L, totalMinor = 2800L)
        val items = listOf(
            SaleItem(saleId = 11L, productId = 2L, productName = "شيبسي", unitPriceMinor = 1000L, quantity = 3),
        )
        val receipt = ReceiptModel.fromSale(
            sale = sale,
            items = items,
            payments = listOf(
                Payment(saleId = 11L, amountMinor = 2800L, tipMinor = 0L, method = PaymentMethod.WALLET, paidAtWall = 3000L, idempotencyKey = "k3"),
            ),
            shopName = "محل الألعاب",
        )

        assertEquals(ReceiptKind.SALE, receipt.kind)
        assertEquals("#11", receipt.reference)
        assertEquals(2_000L, receipt.dateTimeMillis)
        assertEquals("منى", receipt.customerName)
        assertEquals(listOf(ReceiptLine("شيبسي", 3, Money(3000L))), receipt.lines)
        assertEquals(Money(3000L), receipt.subtotal)
        assertEquals(Money(200L), receipt.discount)
        assertEquals(Money.ZERO, receipt.tip)
        assertEquals(Money(2800L), receipt.total)
        assertEquals(PaymentMethod.WALLET, receipt.paymentMethod)
    }

    @Test
    fun saleReceiptWithoutCustomerHasNullCustomer() {
        val sale = Sale(id = 12L, createdAtWall = 2000L, customerName = null, totalMinor = 1000L)
        val receipt = ReceiptModel.fromSale(
            sale = sale,
            items = listOf(SaleItem(saleId = 12L, productId = 2L, productName = "شيبسي", unitPriceMinor = 1000L, quantity = 1)),
            payments = emptyList(),
            shopName = "محل الألعاب",
        )

        assertNull(receipt.customerName)
        assertNull(receipt.paymentMethod)
    }

    @Test
    fun pointsPassThroughToTheReceiptAndDefaultToNull() {
        val withPoints = ReceiptModel.fromSession(
            session = finishedSession(),
            stationName = "PS5-1",
            items = sessionItems(),
            payments = listOf(cashPayment()),
            playLabel = "وقت اللعب 01:30:00",
            shopName = "محل الألعاب",
            points = 82,
        )
        assertEquals(82, withPoints.points)

        // No customer, no points: the receipt carries null, not zero.
        val withoutPoints = ReceiptModel.fromSession(
            session = finishedSession(customerName = null),
            stationName = "PS5-1",
            items = sessionItems(),
            payments = emptyList(),
            playLabel = "وقت اللعب 01:30:00",
            shopName = "محل الألعاب",
        )
        assertNull(withoutPoints.points)
    }
}
