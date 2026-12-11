package com.deeper.gamedesk.receipt

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.ui.common.Formatting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptTextTest {

    private val labels = ReceiptLabels(
        sessionTitle = "إيصال جلسة",
        saleTitle = "إيصال بيع",
        subtotal = "المجموع الفرعي",
        discount = "الخصم",
        tip = "البقشيش",
        total = "الإجمالي",
        paymentMethod = "طريقة الدفع",
        customer = "العميل",
        points = "النقاط",
    )

    private fun sessionReceipt() = ReceiptModel(
        shopName = "محل الألعاب",
        dateTimeMillis = 2_000L,
        kind = ReceiptKind.SESSION,
        reference = "PS5-1",
        lines = listOf(
            ReceiptLine("وقت اللعب 01:30:00", 1, Money(4500L)),
            ReceiptLine("بيبسي", 2, Money(3000L)),
            ReceiptLine("شيبسي", 1, Money(1000L)),
        ),
        subtotal = Money(8500L),
        discount = Money(500L),
        tip = Money(500L),
        total = Money(5600L),
        paymentMethod = PaymentMethod.CASH,
        customerName = "أحمد",
    )

    @Test
    fun sessionReceiptTextShowsAllLinesInWholePounds() {
        val lines = receiptText(sessionReceipt(), labels, "نقدي", "ج.م")

        assertEquals(
            listOf(
                "إيصال جلسة",
                "محل الألعاب",
                Formatting.dateTime(2_000L),
                "PS5-1",
                "",
                "وقت اللعب 01:30:00: 45 ج.م",
                "بيبسي ×2: 30 ج.م",
                "شيبسي: 10 ج.م",
                "المجموع الفرعي: 85 ج.م",
                "الخصم: 5 ج.م",
                "البقشيش: 5 ج.م",
                "الإجمالي: 56 ج.م",
                "طريقة الدفع: نقدي",
                "العميل: أحمد",
            ),
            lines,
        )
    }

    @Test
    fun receiptTextRoundsHalfPoundsUp() {
        val receipt = sessionReceipt().copy(
            lines = listOf(ReceiptLine("وقت اللعب 01:45:00", 1, Money(5250L))),
            subtotal = Money(5250L),
            discount = Money.ZERO,
            tip = Money.ZERO,
            total = Money(5250L),
        )
        val lines = receiptText(receipt, labels, null, "ج.م")

        assertEquals("وقت اللعب 01:45:00: 53 ج.م", lines[5])
        assertEquals("المجموع الفرعي: 53 ج.م", lines[6])
        assertEquals("الإجمالي: 53 ج.م", lines[7])
    }

    @Test
    fun receiptTextOmitsEmptyDiscountTipPaymentAndCustomer() {
        val receipt = sessionReceipt().copy(
            discount = Money.ZERO,
            tip = Money.ZERO,
            paymentMethod = null,
            customerName = null,
        )
        val lines = receiptText(receipt, labels, null, "ج.م")

        assertEquals(
            listOf(
                "إيصال جلسة",
                "محل الألعاب",
                Formatting.dateTime(2_000L),
                "PS5-1",
                "",
                "وقت اللعب 01:30:00: 45 ج.م",
                "بيبسي ×2: 30 ج.م",
                "شيبسي: 10 ج.م",
                "المجموع الفرعي: 85 ج.م",
                "الإجمالي: 56 ج.م",
            ),
            lines,
        )
    }

    @Test
    fun saleReceiptTextUsesSaleTitle() {
        val receipt = sessionReceipt().copy(kind = ReceiptKind.SALE, reference = "#11")
        val lines = receiptText(receipt, labels, "نقدي", "ج.م")

        assertEquals("إيصال بيع", lines[0])
        assertEquals("#11", lines[3])
    }

    @Test
    fun receiptTextShowsPointsLineWhenPointsArePresent() {
        val lines = receiptText(sessionReceipt().copy(points = 82), labels, "نقدي", "ج.م")

        assertEquals("النقاط: 82", lines.last())
    }

    @Test
    fun receiptTextOmitsPointsLineWhenPointsAreNull() {
        val lines = receiptText(sessionReceipt(), labels, "نقدي", "ج.م")

        assertTrue(lines.none { it.startsWith("النقاط:") })
    }
}
