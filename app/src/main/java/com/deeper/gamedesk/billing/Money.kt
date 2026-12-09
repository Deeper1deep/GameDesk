package com.deeper.gamedesk.billing

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * An amount of money in minor units (piastres for EGP: 1 pound = 100). Money never uses
 * Double or Float anywhere in the app. All arithmetic is overflow-checked.
 */
@JvmInline
value class Money(val minor: Long) : Comparable<Money> {

    operator fun plus(other: Money): Money = Money(Math.addExact(minor, other.minor))

    operator fun minus(other: Money): Money = Money(Math.subtractExact(minor, other.minor))

    operator fun times(quantity: Int): Money = Money(Math.multiplyExact(minor, quantity.toLong()))

    override fun compareTo(other: Money): Int = minor.compareTo(other.minor)

    val isZero: Boolean get() = minor == 0L

    val isNegative: Boolean get() = minor < 0L

    val isPositive: Boolean get() = minor > 0L

    companion object {
        val ZERO = Money(0L)

        const val MINOR_PER_MAJOR = 100L

        fun ofMajor(major: Long): Money = Money(Math.multiplyExact(major, MINOR_PER_MAJOR))


        /**
         * Parses what a person types: "30", "30.5", "٣٠٫٥". Accepts Arabic-Indic digits and the
         * Arabic decimal separator. Returns null for anything else (including commas, which are
         * ambiguous between decimal and thousands separators), negatives and absurd values.
         * More than two decimals are rounded half up.
         */
        fun parse(text: String): Money? {
            val normalized = buildString {
                for (c in text.trim()) {
                    append(
                        when (c) {
                            in '\u0660'..'\u0669' -> '0' + (c - '\u0660')
                            in '\u06F0'..'\u06F9' -> '0' + (c - '\u06F0')
                            '\u066B' -> '.'
                            else -> c
                        },
                    )
                }
            }
            if (!DECIMAL.matches(normalized)) return null
            val minor = BigDecimal(normalized)
                .movePointRight(2)
                .setScale(0, RoundingMode.HALF_UP)
            return try {
                Money(minor.longValueExact())
            } catch (e: ArithmeticException) {
                null
            }
        }

        /**
         * Parses a whole number of pounds: "30", "٣٠" (Arabic-Indic digits accepted).
         * Returns null for anything with a decimal part, negatives, and absurd values.
         */
        fun parseWholeMajor(text: String): Money? {
            val normalized = buildString {
                for (c in text.trim()) {
                    append(
                        when (c) {
                            in '\u0660'..'\u0669' -> '0' + (c - '\u0660')
                            in '\u06F0'..'\u06F9' -> '0' + (c - '\u06F0')
                            else -> c
                        },
                    )
                }
            }
            if (!WHOLE.matches(normalized)) return null
            return try {
                ofMajor(normalized.toLong())
            } catch (e: NumberFormatException) {
                null
            } catch (e: ArithmeticException) {
                null
            }
        }

        private val DECIMAL = Regex("""\d+(\.\d+)?""")

        private val WHOLE = Regex("""\d+""")

    }
}
