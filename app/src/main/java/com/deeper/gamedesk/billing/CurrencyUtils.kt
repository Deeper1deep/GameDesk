package com.deeper.gamedesk.billing

import java.math.BigDecimal

/**
 * Two-decimal Egyptian-pound money for supplier purchases and payments.
 *
 * The rest of the app bills in whole pounds ([Money.parseWholeMajor]); supplier
 * costs are not whole pounds — a unit can cost 12.50 — so this utility works in
 * piastres with exactly two decimal places. The canonical representation is still
 * integer piastres ([Money]); this file only converts between what the owner
 * types and that representation, and formats it back for display.
 *
 * - Parsing accepts Latin and Arabic-Indic digits, an optional thousands grouping
 *   comma, and `.` or `٫` (U+066B) as the decimal separator. More than two
 *   fractional digits are rejected, never rounded: "100.005" is not an amount the
 *   owner meant, it is a typo. Negatives are rejected.
 * - Formatting is always two decimals with thousands grouping and Latin digits:
 *   10000 -> "100.00 ج.م", 125075 -> "1,250.75 ج.م".
 * - No Float or Double anywhere: [BigDecimal] for parsing, integer arithmetic
 *   for everything else.
 */
object CurrencyUtils {

    /** The symbol shown after a formatted amount. The shop default is the same string. */
    const val SYMBOL = "ج.م"

    /**
     * Parses an amount the owner typed into piastres, or null when it is not a
     * valid two-decimal amount: blank, non-numeric, negative, more than two
     * fractional digits, or too large to fit in a [Long] of piastres.
     */
    fun parseToMinor(text: String): Long? {
        val normalized = normalizeDigits(text.trim())
        if (normalized.isEmpty()) return null
        if (normalized.startsWith("-") || normalized.startsWith("+")) return null
        // Grouping commas are display only; strip them before BigDecimal sees them.
        // Scientific notation is not an amount the owner types; reject it outright.
        if ('e' in normalized || 'E' in normalized) return null
        val plain = normalized.replace(",", "")
        val value = try {
            BigDecimal(plain)
        } catch (e: NumberFormatException) {
            return null
        }
        // Two decimals at most: anything finer cannot be represented in piastres
        // and is rejected rather than silently rounded.
        if (value.scale() > 2) return null
        if (value.signum() < 0) return null
        return try {
            value.movePointRight(2).longValueExact()
        } catch (e: ArithmeticException) {
            null
        }
    }

    /** Piastres as an exact EGP value: 12550 -> 125.50. */
    fun toMajor(minor: Long): BigDecimal = BigDecimal.valueOf(minor).movePointLeft(2)

    /** Piastres from an exact EGP value, or null when it has more than two decimals or overflows. */
    fun fromMajor(major: BigDecimal): Long? {
        if (major.scale() > 2) return null
        if (major.signum() < 0) return null
        return try {
            major.movePointRight(2).longValueExact()
        } catch (e: ArithmeticException) {
            null
        }
    }

    /** "100.00 ج.م", "250.50 ج.م", "1,250.75 ج.م". Two decimals, grouped, Latin digits. */
    fun format(minor: Long): String = format(minor, SYMBOL)

    fun format(money: Money): String = format(money.minor)

    fun format(minor: Long, symbol: String): String {
        // Exact decimal text first ("-92233720368547758.08" for Long.MIN_VALUE),
        // then grouping commas into the integer part by hand — digits never
        // depend on the device language, and no magnitude can overflow.
        val plain = BigDecimal.valueOf(minor).movePointLeft(2).setScale(2).toPlainString()
        val sign = if (plain.startsWith("-")) "-" else ""
        val unsigned = plain.removePrefix("-")
        val dot = unsigned.indexOf('.')
        val integerPart = unsigned.substring(0, dot)
        val fractionPart = unsigned.substring(dot + 1)
        val grouped = integerPart.reversed().chunked(3).joinToString(",").reversed()
        return "$sign$grouped.$fractionPart $symbol"
    }

    /**
     * Normalizes what the owner typed: Arabic-Indic digits (٠-٩, ۰-۹) become Latin
     * digits and the Arabic decimal separator (٫) becomes '.', so "١٢٥٫٥٠" parses
     * as 125.50. Everything else is left untouched for BigDecimal to judge.
     */
    private fun normalizeDigits(text: String): String = buildString {
        for (c in text) {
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
}
