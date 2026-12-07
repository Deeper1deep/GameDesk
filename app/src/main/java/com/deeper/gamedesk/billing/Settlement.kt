package com.deeper.gamedesk.billing

enum class PaymentStatus { UNPAID, PARTIAL, PAID }

/**
 * What has been collected against a bill. A finished session is not "collected money":
 * only recorded payments count. Overpaying is rejected here so a bill can never go negative.
 */
data class Settlement(val total: Money, val paid: Money) {
    init {
        require(!total.isNegative) { "Total cannot be negative" }
        require(!paid.isNegative) { "Paid cannot be negative" }
        require(paid <= total) { "Payments exceed the total" }
    }

    val remaining: Money get() = total - paid

    val status: PaymentStatus
        get() = when {
            remaining.isZero -> PaymentStatus.PAID
            paid.isZero -> PaymentStatus.UNPAID
            else -> PaymentStatus.PARTIAL
        }

    /** The settlement after one more payment. The amount must be positive and at most [remaining]. */
    fun withPayment(amount: Money): Settlement {
        require(amount.isPositive) { "Payment must be positive" }
        require(amount <= remaining) { "Payment exceeds the remaining amount" }
        return copy(paid = paid + amount)
    }

    companion object {

        fun of(total: Money, payments: List<Money>): Settlement {
            require(payments.all { it.isPositive }) { "Every payment must be positive" }
            return Settlement(total, payments.fold(Money.ZERO) { sum, p -> sum + p })
        }
    }
}
