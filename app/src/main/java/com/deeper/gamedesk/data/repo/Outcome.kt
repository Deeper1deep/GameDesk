package com.deeper.gamedesk.data.repo

/** Result of a repository operation. Expected failures are values, not exceptions. */
sealed interface Outcome<out T> {
    data class Ok<out T>(val value: T) : Outcome<T>

    data class Fail(val reason: FailReason) : Outcome<Nothing>
}

enum class FailReason {
    INVALID_INPUT,
    DUPLICATE_NUMBER,
    DUPLICATE_NAME,
    STATION_UNAVAILABLE,
    STATION_BUSY,
    NOT_FOUND,
    INVALID_STATE,
    OVERPAYMENT,
    INSUFFICIENT_STOCK,
    ALREADY_CLOSED,
    INVALID_BACKUP,
    WRONG_PIN,
}
