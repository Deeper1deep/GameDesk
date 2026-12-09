package com.deeper.gamedesk.billing

enum class PaymentStatus { UNPAID, PARTIAL, PAID }

/**
 * What has been collected against a bill. A finished session is not "collected money":
 * only recorded payments count. Paying more than the total is allowed: the extra is [change]
 * owed back to the customer, and the bill counts as settled.
 */
data class Settlement(val total: Money, val paid: Money) {
    init {
        require(!total.isNegative) { "Total cannot be negative" }
        require(!paid.isNegative) { "Paid cannot be negative" }
    }

    /** Debt still owed by the customer; zero once the payments cover the total. */
    val remaining: Money get() = if (total.minor > paid.minor) total - paid else Money.ZERO

    /** Money owed back to the customer when they paid more than the total; zero otherwise. */
    val change: Money get() = if (paid.minor > total.minor) paid - total else Money.ZERO

    val status: PaymentStatus
        get() = when {
            remaining.isZero -> PaymentStatus.PAID
            paid.isZero -> PaymentStatus.UNPAID
            else -> PaymentStatus.PARTIAL
        }

    /** The settlement after one more payment. The amount must be positive; it may exceed [remaining]. */
    fun withPayment(amount: Money): Settlement {
        require(amount.isPositive) { "Payment must be positive" }
        return copy(paid = paid + amount)
    }

    companion object {

        fun of(total: Money, payments: List<Money>): Settlement {
            require(payments.all { it.isPositive }) { "Every payment must be positive" }
            return Settlement(total, payments.fold(Money.ZERO) { sum, p -> sum + p })
        }
    }
}
