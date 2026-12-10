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
    fun perMinuteIsProRataThenRoundsToWholePounds() {

        assertEquals(100L, charge(1, config())) // 0.50 -> 1
        assertEquals(1_600L, charge(31, config())) // 15.50 -> 16
    }

    @Test
    fun defaultRoundsToTheNearestMinute() {
        val c = config()
        assertEquals(0L, BillingEngine.sessionCharge(29_999L, c).minor) // under 30 s -> 0 min
        assertEquals(100L, BillingEngine.sessionCharge(30_000L, c).minor) // 30 s -> 1 min = 0.50 -> 1
        assertEquals(100L, BillingEngine.sessionCharge(61_000L, c).minor) // 61 s -> 1 min
        assertEquals(100L, BillingEngine.sessionCharge(89_999L, c).minor) // 89.9 s -> 1 min
        assertEquals(100L, BillingEngine.sessionCharge(90_000L, c).minor) // 90 s -> 2 min = 1.00
        assertEquals(1_500L, BillingEngine.sessionCharge(30 * minute + 29_000L, c).minor)
        assertEquals(1_600L, BillingEngine.sessionCharge(30 * minute + 30_000L, c).minor) // 15.50 -> 16
    }

    @Test
    fun roundUpPerMinuteChargesEveryStartedMinute() {
        val c = config(RoundingPolicy.PER_MINUTE_UP)
        assertEquals(100L, BillingEngine.sessionCharge(61_000L, c).minor) // 2 started minutes
        assertEquals(100L, BillingEngine.sessionCharge(1L, c).minor) // even 1 ms starts a minute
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
        assertEquals(800L, charge(15, c)) // 7.50 -> 8
        assertEquals(1_500L, charge(16, c)) // 16 -> 30
        assertEquals(800L, charge(1, c)) // 1 -> 15
        assertEquals(2_300L, charge(45, c)) // 22.50 -> 23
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
    fun minimumChargeIsRoundedUpToWholePounds() {
        // A stored minimum of 1.50 must never produce a 1.50 charge: whole pounds only.
        val c = config(minimum = Money(150))
        assertEquals(200L, charge(1, c)) // 1 min = 0.50 -> 1.00, below the 1.50 minimum, up to 2.00
        assertEquals(300L, charge(5, c)) // 5 min = 2.50 -> 3.00, above the rounded minimum
        assertEquals(1_500L, charge(30, c)) // above the minimum: unchanged
        // An exact whole-pound minimum is untouched, and zero stays zero.
        assertEquals(1_000L, charge(5, config(minimum = Money(1_000))))
        assertEquals(300L, charge(5, config(minimum = Money.ZERO))) // 5 min = 2.50 -> 3
        assertEquals(100L, BillingEngine.roundUpToWholePounds(1))
        assertEquals(100L, BillingEngine.roundUpToWholePounds(100))
        assertEquals(0L, BillingEngine.roundUpToWholePounds(0))
    }

    @Test

    fun zeroPlayTimeCostsNothingEvenWithMinimum() {
        val c = config(minimum = Money.ofMajor(10))
        assertEquals(0L, charge(0, c))
    }

    @Test
    fun amountsRoundHalfUpToTheWholePound() {
        // 30 minutes at 77/hour = 38.50 -> 39; at 76/hour = 38.00 -> 38
        assertEquals(3_900L, charge(30, config(rate = Money.ofMajor(77))))
        assertEquals(3_800L, charge(30, config(rate = Money.ofMajor(76))))
        // 30 minutes at 45/hour = 22.50 -> 23
        assertEquals(2_300L, charge(30, config(rate = Money.ofMajor(45))))
        // a tiny amount rounds away: 1 minute at 10/hour = 0.17 -> 0
        assertEquals(0L, charge(1, config(rate = Money.ofMajor(10))))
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
    fun anAbsurdRateOverflowsInsteadOfProducingABill() {
        // 30 billion pounds an hour for one hour: rate * billable time overflows Long.
        // The engine keeps overflow-checked arithmetic and throws; the repository maps
        // that to a failed finish instead of a crash (see AuditSuspectsTest, S3).
        assertThrows(ArithmeticException::class.java) {
            BillingEngine.sessionCharge(60 * minute, config(rate = Money(3_000_000_000_000L)))
        }
    }

    @Test
    fun roundingUpTheLargestStoredAmountOverflows() {
        assertThrows(ArithmeticException::class.java) {
            BillingEngine.roundUpToWholePounds(Long.MAX_VALUE)
        }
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
