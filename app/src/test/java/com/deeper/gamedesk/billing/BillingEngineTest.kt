package com.deeper.gamedesk.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BillingEngineTest {

    private val minute = 60_000L
    private val rate30 = Money.ofMajor(30) // 30 pounds per hour

    private fun config(
        rounding: RoundingPolicy = RoundingPolicy.PER_MINUTE_NEAREST,
        minimum: Money = Money.ZERO,
        rate: Money = rate30,
    ) = PricingConfig(rate, rounding, minimum)

    private fun charge(minutes: Long, config: PricingConfig) =
        BillingEngine.sessionCharge(minutes * minute, config).minor

    @Test
    fun thirtyMinutesAtThirtyPerHourIsFifteen() {
        assertEquals(1_500L, charge(30, config()))
    }

    @Test
    fun ninetyMinutesAtThirtyPerHourIsFortyFive() {
        assertEquals(4_500L, charge(90, config()))
    }

    @Test
    fun perMinuteIsProRataWithNoHourRounding() {

        assertEquals(50L, charge(1, config()))
        assertEquals(1_550L, charge(31, config()))
    }

    @Test
    fun defaultRoundsToTheNearestMinute() {
        val c = config()
        assertEquals(0L, BillingEngine.sessionCharge(29_999L, c).minor) // under 30 s -> 0 min
        assertEquals(50L, BillingEngine.sessionCharge(30_000L, c).minor) // 30 s -> 1 min
        assertEquals(50L, BillingEngine.sessionCharge(61_000L, c).minor) // 61 s -> 1 min
        assertEquals(50L, BillingEngine.sessionCharge(89_999L, c).minor) // 89.9 s -> 1 min
        assertEquals(100L, BillingEngine.sessionCharge(90_000L, c).minor) // 90 s -> 2 min
        assertEquals(1_500L, BillingEngine.sessionCharge(30 * minute + 29_000L, c).minor)
        assertEquals(1_550L, BillingEngine.sessionCharge(30 * minute + 30_000L, c).minor)
    }

    @Test
    fun roundUpPerMinuteChargesEveryStartedMinute() {
        val c = config(RoundingPolicy.PER_MINUTE_UP)
        assertEquals(100L, BillingEngine.sessionCharge(61_000L, c).minor) // 2 started minutes
        assertEquals(50L, BillingEngine.sessionCharge(1L, c).minor) // even 1 ms starts a minute
        assertEquals(1_500L, BillingEngine.sessionCharge(30 * minute, c).minor)
    }

    @Test
    fun nearestMinuteSessionShorterThanHalfAMinuteIsFreeEvenWithMinimum() {
        val c = config(minimum = Money.ofMajor(10))
        assertEquals(0L, BillingEngine.sessionCharge(20_000L, c).minor)
        assertEquals(1_000L, BillingEngine.sessionCharge(40_000L, c).minor) // 1 min -> minimum applies
    }

    @Test

    fun roundUpToFifteenMinutes() {
        val c = config(RoundingPolicy.UP_15_MIN)
        assertEquals(750L, charge(15, c))
        assertEquals(1_500L, charge(16, c)) // 16 -> 30
        assertEquals(750L, charge(1, c)) // 1 -> 15
        assertEquals(2_250L, charge(45, c))
    }

    @Test
    fun roundUpToThirtyMinutes() {
        val c = config(RoundingPolicy.UP_30_MIN)
        assertEquals(1_500L, charge(30, c))
        assertEquals(3_000L, charge(31, c)) // 31 -> 60
        assertEquals(1_500L, charge(10, c))
    }

    @Test
    fun roundUpToFullHour() {
        val c = config(RoundingPolicy.UP_60_MIN)
        assertEquals(3_000L, charge(60, c))
        assertEquals(6_000L, charge(61, c)) // 61 -> 120
        assertEquals(3_000L, charge(5, c))
    }

    @Test
    fun minimumChargeAppliesWhenComputedIsLower() {
        val c = config(minimum = Money.ofMajor(10))
        assertEquals(1_000L, charge(5, c)) // 5 min = 2.50 -> minimum 10
        assertEquals(1_500L, charge(30, c)) // above the minimum: unchanged
    }

    @Test

    fun zeroPlayTimeCostsNothingEvenWithMinimum() {
        val c = config(minimum = Money.ofMajor(10))
        assertEquals(0L, charge(0, c))
    }

    @Test
    fun amountsAreRoundedHalfUpToTheMinorUnit() {
        // 90 piastres/hour: 1 minute = 1.5 piastres -> 2; 3 minutes = 4.5 -> 5
        val c = config(rate = Money(90))
        assertEquals(2L, charge(1, c))
        assertEquals(5L, charge(3, c))
        // 10 pounds/hour: 1 minute = 16.67 piastres -> 17
        assertEquals(17L, charge(1, config(rate = Money.ofMajor(10))))
    }

    @Test
    fun veryLongSessionIsExact() {
        assertEquals(78_000L, charge(26 * 60, config())) // 26 hours
    }

    @Test
    fun laterPriceChangesDoNotAffectASessionThatKeptItsOwnConfig() {
        val frozenAtStart = config(rate = Money.ofMajor(30))
        val stationAfterEdit = config(rate = Money.ofMajor(50))
        assertEquals(4_500L, charge(90, frozenAtStart))
        assertEquals(7_500L, charge(90, stationAfterEdit)) // only sessions started later use this
        assertEquals(4_500L, charge(90, frozenAtStart)) // the old one is unchanged
    }

    @Test
    fun negativeDurationIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {

            BillingEngine.sessionCharge(-1L, config())
        }
    }

    @Test
    fun invoiceCombinesPlayItemsAndDiscount() {
        val items = listOf(
            LineItem(Money.ofMajor(10), 2), // 20
            LineItem(Money(1_550), 1), // 15.50
        )
        val invoice = BillingEngine.buildInvoice(Money.ofMajor(45), items, discount = Money.ofMajor(5))
        assertEquals(3_550L, invoice.itemsTotal.minor)
        assertEquals(8_050L, invoice.subtotal.minor)
        assertEquals(7_550L, invoice.total.minor)
    }

    @Test
    fun invoiceRejectsADiscountLargerThanTheBill() {
        assertThrows(IllegalArgumentException::class.java) {
            BillingEngine.buildInvoice(Money.ofMajor(10), emptyList(), discount = Money.ofMajor(11))
        }
    }

    @Test
    fun lineItemRejectsNonPositiveQuantity() {
        assertThrows(IllegalArgumentException::class.java) { LineItem(Money.ofMajor(1), 0) }
    }
}
