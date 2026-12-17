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

    /** The signed-in staff member's role does not grant the attempted operation. */
    UNAUTHORIZED,

    /** A staff phone number is already registered to another account. */
    DUPLICATE_PHONE,

    /** A staff phone number is not a plausible Egyptian mobile number. */
    INVALID_PHONE,

    /** A staff passcode is not at least six digits (or equals the phone number). */
    INVALID_PASSCODE,

    /** Sign-in failed; deliberately does not say whether the phone exists. */
    INVALID_CREDENTIALS,

    /** Sign-in was refused because the account is deactivated. */
    INACTIVE_ACCOUNT,

    /** Too many wrong credentials: attempts are refused (unverified) until the lockout ends. */
    LOCKED_OUT,

    /** The operation would leave staff mode without an active owner. */
    LAST_OWNER,

    /** The change would leave no active owner holding MANAGE_STAFF. */
    LAST_OWNER_MANAGE_STAFF,

    /** The picked backup is password-protected; a password is required first. */
    BACKUP_PASSWORD_REQUIRED,

    /** Backup decryption failed authentication: wrong password or tampered file. */
    BACKUP_WRONG_PASSWORD,

    /** The encrypted backup envelope is structurally damaged or truncated. */
    BACKUP_CORRUPT,

    /** The encrypted backup envelope version or algorithms are not supported. */
    BACKUP_UNSUPPORTED,

    /** Creating the (encrypted) backup file failed. */
    BACKUP_EXPORT_FAILED,

    /** Restoring the backup file failed before validation could run. */
    BACKUP_IMPORT_FAILED,

    /** An empty backup password was supplied. */
    BACKUP_PASSWORD_EMPTY,

    /** This device is a read-only sync mirror; business writes belong on the primary. */
    MIRROR_READ_ONLY,
}
