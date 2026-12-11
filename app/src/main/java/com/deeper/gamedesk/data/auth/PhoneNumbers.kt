package com.deeper.gamedesk.data.auth

/**
 * Egyptian phone-number normalization for staff sign-in identifiers. The
 * number as typed is kept for display; [normalize] produces the canonical
 * form that is stored in `staff.normalizedPhone`, uniqueness-checked, and
 * matched at sign-in — so "0100 123 4567", "+20 100-123-4567" and the same
 * number in Arabic-Indic digits are one account, not three.
 */
object PhoneNumbers {

    private val EGYPTIAN_MOBILE = Regex("^01[0-9]{9}$")

    /**
     * Canonical form: Latin digits, no spaces/dashes/parentheses, and an
     * international +20 / 0020 prefix folded back to the local leading 0.
     * Anything else is left as its digits so validation can reject it.
     */
    fun normalize(raw: String): String {
        val digits = buildString(raw.length) {
            raw.forEach { c ->
                when (c) {
                    in '0'..'9' -> append(c)
                    in '٠'..'٩' -> append('0' + (c - '٠'))
                    in '۰'..'۹' -> append('0' + (c - '۰'))
                    '+' -> if (isEmpty()) append(c)
                    else -> Unit // spaces, dashes, parentheses and anything else is dropped
                }
            }
        }
        return when {
            digits.startsWith("+20") -> "0" + digits.drop(3)
            digits.startsWith("0020") -> "0" + digits.drop(4)
            else -> digits
        }
    }

    /** True when [raw] normalizes to a plausible Egyptian mobile number (01 + 9 digits). */
    fun isValid(raw: String): Boolean = EGYPTIAN_MOBILE.matches(normalize(raw))
}
