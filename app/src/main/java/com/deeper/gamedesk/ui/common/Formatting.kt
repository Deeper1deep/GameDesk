package com.deeper.gamedesk.ui.common

import com.deeper.gamedesk.billing.Money

/** Pure text formatting, kept free of Android so it can be unit tested. */
object Formatting {

    /** "1,250", "45.50": thousands separated, decimals only when there are some. No floating point. */
    fun money(amount: Money): String {
        val absolute = if (amount.minor < 0) -amount.minor else amount.minor
        val major = absolute / Money.MINOR_PER_MAJOR
        val fraction = absolute % Money.MINOR_PER_MAJOR
        val grouped = major.toString().reversed().chunked(3).joinToString(",").reversed()
        val sign = if (amount.minor < 0) "-" else ""
        return if (fraction == 0L) {
            "$sign$grouped"
        } else {
            "$sign$grouped.${fraction.toString().padStart(2, '0')}"
        }
    }

    fun moneyWithSymbol(amount: Money, symbol: String): String = "${money(amount)} $symbol"

    /** Elapsed time as HH:MM:SS. Hours keep growing past 99 instead of wrapping. */
    fun duration(millis: Long): String {
        val totalSeconds = (if (millis < 0) 0L else millis) / 1_000
        val hours = totalSeconds / 3_600
        val minutes = totalSeconds % 3_600 / 60
        val seconds = totalSeconds % 60
        // Built by hand (not String.format) so digits never depend on the device language.
        return "${two(hours)}:${two(minutes)}:${two(seconds)}"
    }


    private fun two(value: Long): String = value.toString().padStart(2, '0')
}
