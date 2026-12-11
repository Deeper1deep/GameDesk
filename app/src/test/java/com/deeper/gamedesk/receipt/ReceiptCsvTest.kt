package com.deeper.gamedesk.receipt

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.ui.common.Formatting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptCsvTest {

    private val headers = ReceiptCsvHeaders(
        date = "التاريخ",
        kind = "النوع",
        reference = "المرجع",
        customer = "العميل",
        subtotal = "المجموع الفرعي",
        discount = "الخصم",
        tip = "البقشيش",
        total = "الإجمالي",
        paymentMethod = "طريقة الدفع",
    )

    private fun receipt(customer: String? = "أحمد") = ReceiptModel(
        shopName = "محل الألعاب",
        dateTimeMillis = 2_000L,
        kind = ReceiptKind.SESSION,
        reference = "PS5-1",
        lines = listOf(ReceiptLine("وقت اللعب 01:30:00", 1, Money(4500L))),
        subtotal = Money(8500L),
        discount = Money(500L),
        tip = Money(500L),
        total = Money(5600L),
        paymentMethod = PaymentMethod.CASH,
        customerName = customer,
    )

    private val kindLabel: (ReceiptKind) -> String = { if (it == ReceiptKind.SESSION) "جلسة" else "بيع" }
    private val methodLabel: (PaymentMethod?) -> String = { if (it == PaymentMethod.CASH) "نقدي" else "" }

    @Test
    fun csvHasBomHeaderAndOneRowPerReceipt() {
        val sale = receipt().copy(
            kind = ReceiptKind.SALE,
            reference = "#11",
            customerName = "منى",
            subtotal = Money(3000L),
            discount = Money.ZERO,
            tip = Money.ZERO,
            total = Money(3000L),
            paymentMethod = null,
        )
        val text = receiptCsv(listOf(receipt(), sale), headers, kindLabel, methodLabel)
        val date = Formatting.dateTime(2_000L)

        assertTrue(text.startsWith("\uFEFF"))
        assertEquals(
            "\uFEFF" +
                "التاريخ,النوع,المرجع,العميل,المجموع الفرعي,الخصم,البقشيش,الإجمالي,طريقة الدفع\r\n" +
                "$date,جلسة,PS5-1,أحمد,85,5,5,56,نقدي\r\n" +
                "$date,بيع,#11,منى,30,0,0,30,\r\n",
            text,
        )
    }

    @Test
    fun csvEscapesCommasQuotesAndNewlines() {
        val withComma = receipt(customer = "أحمد, علي")
        val withQuote = receipt(customer = "أحمد \"الكبير\"")
        val text = receiptCsv(listOf(withComma, withQuote), headers, kindLabel, methodLabel)
        val date = Formatting.dateTime(2_000L)

        assertEquals(
            "\uFEFF" +
                "التاريخ,النوع,المرجع,العميل,المجموع الفرعي,الخصم,البقشيش,الإجمالي,طريقة الدفع\r\n" +
                "$date,جلسة,PS5-1,\"أحمد, علي\",85,5,5,56,نقدي\r\n" +
                "$date,جلسة,PS5-1,\"أحمد \"\"الكبير\"\"\",85,5,5,56,نقدي\r\n",
            text,
        )
    }

    @Test
    fun csvUsesPlainWholePoundsWithoutGrouping() {
        val big = receipt().copy(
            subtotal = Money(125_000L),
            discount = Money.ZERO,
            tip = Money.ZERO,
            total = Money(125_250L),
        )
        val text = receiptCsv(listOf(big), headers, kindLabel, methodLabel)
        val date = Formatting.dateTime(2_000L)

        assertEquals(
            "\uFEFF" +
                "التاريخ,النوع,المرجع,العميل,المجموع الفرعي,الخصم,البقشيش,الإجمالي,طريقة الدفع\r\n" +
                "$date,جلسة,PS5-1,أحمد,1250,0,0,1253,نقدي\r\n",
            text,
        )
    }

    @Test
    fun csvLeavesEmptyCustomerBlank() {
        val text = receiptCsv(listOf(receipt(customer = null)), headers, kindLabel, methodLabel)
        val date = Formatting.dateTime(2_000L)

        assertEquals(
            "\uFEFF" +
                "التاريخ,النوع,المرجع,العميل,المجموع الفرعي,الخصم,البقشيش,الإجمالي,طريقة الدفع\r\n" +
                "$date,جلسة,PS5-1,,85,5,5,56,نقدي\r\n",
            text,
        )
    }
}
