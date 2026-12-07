package com.deeper.gamedesk.billing

/** Whether a partial bucket is rounded up always, or to whichever bucket is nearer. */
enum class BucketMode { UP, NEAREST }

/**
 * How play time is rounded before it is priced. Time is rounded to a whole number of buckets.
 * Stored by enum name in the database, so never rename a constant.
 */
enum class RoundingPolicy(val bucketMillis: Long, val mode: BucketMode) {
    /** Pro rata per minute, rounded to the NEAREST minute (30 seconds rounds up). Default. */
    PER_MINUTE_NEAREST(60_000L, BucketMode.NEAREST),

    /** Pro rata per minute, every started minute is charged in full. */
    PER_MINUTE_UP(60_000L, BucketMode.UP),

    UP_15_MIN(15 * 60_000L, BucketMode.UP),
    UP_30_MIN(30 * 60_000L, BucketMode.UP),
    UP_60_MIN(60 * 60_000L, BucketMode.UP),
}

/**
 * The pricing rules of one session. A session copies these values when it starts and keeps them
 * for its whole life, so editing a station's price later never changes an old or running session.
 */
data class PricingConfig(
    val hourlyRate: Money,
    val rounding: RoundingPolicy = RoundingPolicy.PER_MINUTE_NEAREST,
    /** Charged instead of the computed amount when the computed amount is lower (and billable time > 0). */
    val minimumCharge: Money = Money.ZERO,
) {
    init {

        require(!hourlyRate.isNegative) { "Hourly rate cannot be negative" }
        require(!minimumCharge.isNegative) { "Minimum charge cannot be negative" }
    }
}
