package com.deeper.gamedesk.ui.sales

import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Customer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PosCheckoutHelpersTest {

    private fun pounds(value: Long) = Money.ofMajor(value)

    @Test
    fun blankCashReceivedShowsNothing() {
        assertEquals(CashChange.NotEntered, cashChange("", pounds(85)))
        assertEquals(CashChange.NotEntered, cashChange("   ", pounds(85)))
    }

    @Test
    fun moreCashThanDueGivesTheChangeBack() {
        assertEquals(CashChange.GiveBack(pounds(15)), cashChange("100", pounds(85)))
        assertEquals(CashChange.GiveBack(Money.ZERO), cashChange("85", pounds(85)))
    }

    @Test
    fun lessCashThanDueShowsWhatIsMissing() {
        assertEquals(CashChange.Short(pounds(35)), cashChange("50", pounds(85)))
    }

    @Test
    fun cashThatIsNotAPositiveWholeNumberIsInvalid() {
        assertEquals(CashChange.Invalid, cashChange("abc", pounds(85)))
        assertEquals(CashChange.Invalid, cashChange("0", pounds(85)))
    }

    private fun customer(id: Long, name: String, phone: String? = null) =
        Customer(id = id, name = name, phone = phone, createdAtWall = 0L)

    private val customers = listOf(
        customer(1, "Sara Ahmed", "01012345678"),
        customer(2, "Saad Ali"),
        customer(3, "Mona", "01155550000"),
    )

    @Test
    fun customerSuggestionsNeedAtLeastTwoLetters() {
        assertTrue(customers.matching("").isEmpty())
        assertTrue(customers.matching("s").isEmpty())
        assertTrue(customers.matching(" s ").isEmpty())
    }

    @Test
    fun customerSuggestionsMatchNameIgnoringCaseOrPhone() {
        assertEquals(listOf(1L, 2L), customers.matching("sa").map { it.id })
        assertEquals(listOf(3L), customers.matching("MON").map { it.id })
        assertEquals(listOf(1L), customers.matching("0101").map { it.id })
        assertTrue(customers.matching("zz").isEmpty())
    }

    @Test
    fun customerSuggestionsAreLimited() {
        val many = (1L..10L).map { customer(it, "Ali $it") }
        assertEquals(4, many.matching("ali").size)
        assertEquals(2, many.matching("ali", limit = 2).size)
    }
}
