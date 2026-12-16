package com.deeper.gamedesk.receipt

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.ui.common.Formatting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InvoiceContentTest {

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
        itemHeader = "البند",
        quantityHeader = "الكمية",
        amountHeader = "المبلغ",
        dateLabel = "التاريخ",
        sessionReferenceLabel = "الجهاز",
        saleReferenceLabel = "رقم الإيصال",
        thanks = "شكراً لزيارتكم",
    )

    private fun model(
        kind: ReceiptKind = ReceiptKind.SESSION,
        discount: Long = 500L,
        tip: Long = 500L,
        customer: String? = "أحمد",
        points: Int? = 12,
        method: PaymentMethod? = PaymentMethod.CASH,
    ) = ReceiptModel(
        shopName = "محل الألعاب",
        dateTimeMillis = 2_000L,
        kind = kind,
        reference = if (kind == ReceiptKind.SESSION) "PS5-1" else "#42",
        lines = listOf(
            ReceiptLine("وقت اللعب 01:30:00", 1, Money(4500L)),
            ReceiptLine("بيبسي", 2, Money(3000L)),
        ),
        subtotal = Money(7500L),
        discount = Money(discount),
        tip = Money(tip),
        total = Money(7500L - discount + tip),
        paymentMethod = method,
        customerName = customer,
        points = points,
    )

    @Test
    fun invoiceCarriesTheSameValuesAsTheReceiptText() {
        val c = invoiceContent(model(), labels, "نقدي", "ج.م")

        assertEquals("إيصال جلسة", c.title)
        assertEquals("محل الألعاب", c.shopName)
        assertEquals(
            listOf(
                InvoiceField("التاريخ", Formatting.dateTime(2_000L)),
                InvoiceField("الجهاز", "PS5-1"),
            ),
            c.meta,
        )
        assertEquals(InvoiceField("العميل", "أحمد"), c.customer)
        assertEquals(
            listOf(
                InvoiceRow("وقت اللعب 01:30:00", 1, "45 ج.م"),
                InvoiceRow("بيبسي", 2, "30 ج.م"),
            ),
            c.rows,
        )
        assertEquals(
            listOf(
                InvoiceField("المجموع الفرعي", "75 ج.م"),
                InvoiceField("الخصم", "5 ج.م"),
                InvoiceField("البقشيش", "5 ج.م"),
            ),
            c.summary,
        )
        assertEquals(InvoiceField("الإجمالي", "75 ج.م"), c.total)
        assertEquals(
            listOf(InvoiceField("طريقة الدفع", "نقدي"), InvoiceField("النقاط", "12")),
            c.details,
        )
    }

    @Test
    fun saleUsesTheSaleReferenceLabel() {
        val c = invoiceContent(model(kind = ReceiptKind.SALE), labels, "نقدي", "ج.م")

        assertEquals("إيصال بيع", c.title)
        assertEquals(InvoiceField("رقم الإيصال", "#42"), c.meta[1])
    }

    @Test
    fun emptyPartsAreLeftOut() {
        val c = invoiceContent(
            model(discount = 0L, tip = 0L, customer = " ", points = null, method = null),
            labels,
            null,
            "ج.م",
        )

        assertNull(c.customer)
        assertEquals(listOf(InvoiceField("المجموع الفرعي", "75 ج.م")), c.summary)
        assertEquals(emptyList<InvoiceField>(), c.details)
    }
}
