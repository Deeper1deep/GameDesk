package com.deeper.gamedesk.billing

/** A product line on a session or sale. The unit price is the price at the time of sale. */
data class LineItem(val unitPrice: Money, val quantity: Int) {
    init {
        require(quantity > 0) { "Quantity must be positive" }
        require(!unitPrice.isNegative) { "Unit price cannot be negative" }
    }

    val total: Money get() = unitPrice * quantity
}

/** The amounts on a bill. [total] is what the customer owes, not what has been collected. */
data class Invoice(
    val playCharge: Money,
    val itemsTotal: Money,
    val discount: Money,
) {
    val subtotal: Money get() = playCharge + itemsTotal
    val total: Money get() = subtotal - discount
}

/** Pure billing logic. No Android, no clock, no database: everything is a function of its inputs. */
object BillingEngine {
    const val MILLIS_PER_HOUR = 3_600_000L

    /**
     * Play time rounded to a whole number of buckets, either always up or to the nearest bucket
     * (a half bucket rounds up), depending on the policy. Zero stays zero. With a nearest policy,
     * play shorter than half a bucket rounds down to zero.
     */
    fun billableMillis(activeMillis: Long, policy: RoundingPolicy): Long {

        require(activeMillis >= 0) { "Duration cannot be negative" }
        if (activeMillis == 0L) return 0L
        val bucket = policy.bucketMillis
        val buckets = when (policy.mode) {
            BucketMode.UP -> -Math.floorDiv(-activeMillis, bucket) // ceiling division
            BucketMode.NEAREST -> Math.floorDiv(activeMillis + bucket / 2, bucket)
        }
        return Math.multiplyExact(buckets, bucket)
    }

    /**
     * The price of [activeMillis] of play time: hourly rate pro rata over the billable time,
     * rounded half up to the nearest whole pound (38.33 -> 38, 38.50 -> 39), then raised to the
     * minimum charge if needed. The minimum itself is rounded UP to a whole pound first, so a
     * stored minimum of 1.50 can never produce a 1.50 charge: whole pounds only. Nothing is
     * charged (not even the minimum) when the billable time is zero.
     */
    fun sessionCharge(activeMillis: Long, config: PricingConfig): Money {
        val billable = billableMillis(activeMillis, config.rounding)
        if (billable == 0L) return Money.ZERO
        val numerator = Math.multiplyExact(config.hourlyRate.minor, billable)
        val raw = (numerator + MILLIS_PER_HOUR / 2) / MILLIS_PER_HOUR // half up, numerator >= 0
        val wholePounds =
            ((raw + Money.MINOR_PER_MAJOR / 2) / Money.MINOR_PER_MAJOR) * Money.MINOR_PER_MAJOR
        val minimumWholePounds = roundUpToWholePounds(config.minimumCharge.minor)
        return Money(maxOf(wholePounds, minimumWholePounds))
    }

    /** Rounds a minor amount up to a whole number of pounds (150 -> 200, 100 -> 100, 0 -> 0). */
    fun roundUpToWholePounds(minor: Long): Long {
        require(minor >= 0) { "Amount cannot be negative" }
        val pounds = Math.floorDiv(minor, Money.MINOR_PER_MAJOR)
        val remainder = if (minor % Money.MINOR_PER_MAJOR == 0L) 0L else 1L
        return Math.multiplyExact(Math.addExact(pounds, remainder), Money.MINOR_PER_MAJOR)
    }

    fun buildInvoice(
        playCharge: Money,
        items: List<LineItem>,
        discount: Money = Money.ZERO,
    ): Invoice = buildInvoice(
        playCharge = playCharge,
        itemsTotal = items.fold(Money.ZERO) { sum, item -> sum + item.total },
        discount = discount,
    )


    /** Same as above for a products total that is already summed (for example by the database). */
    fun buildInvoice(
        playCharge: Money,
        itemsTotal: Money,
        discount: Money = Money.ZERO,
    ): Invoice {
        require(!playCharge.isNegative) { "Play charge cannot be negative" }
        require(!itemsTotal.isNegative) { "Items total cannot be negative" }
        require(!discount.isNegative) { "Discount cannot be negative" }
        require(discount <= playCharge + itemsTotal) { "Discount exceeds the bill" }
        return Invoice(playCharge = playCharge, itemsTotal = itemsTotal, discount = discount)
    }
}
