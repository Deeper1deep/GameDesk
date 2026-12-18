package com.deeper.gamedesk.data.auth

import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import java.security.spec.InvalidKeySpecException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** A derived credential verifier: everything stored for one staff passcode, nothing reversible. */
class CredentialMaterial(
    val salt: ByteArray,
    val hash: ByteArray,
    val version: Int,
)

/**
 * Derives and verifies employee passcode verifiers with Android platform APIs
 * only: SecureRandom salts, PBKDF2WithHmacSHA256, constant-time comparison.
 * No plaintext passcode is ever stored, logged, or returned; temporary char
 * arrays and key specs are cleared after use. If the algorithm is unavailable
 * the service fails closed (throws) rather than falling back to anything
 * weaker.
 *
 * [iterations] is a constructor parameter so tests can lower the cost;
 * production always uses the default of at least 210,000.
 */
class CredentialService(
    private val iterations: Int = DEFAULT_ITERATIONS,
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    companion object {
        const val DEFAULT_ITERATIONS = 210_000
        const val SALT_BYTES = 16
        const val KEY_BITS = 256
        const val MIN_PASSCODE_LENGTH = 6
        const val MIN_QUICK_PIN_LENGTH = 4
        const val MAX_QUICK_PIN_LENGTH = 6

        /** credentialVersion of the PBKDF2 format written by this service. */
        const val CURRENT_VERSION = 1

        /** credentialVersion meaning "no credential set" (staff restored from a backup). */
        const val NO_CREDENTIAL_VERSION = 0
    }

    /**
     * A passcode is at least [MIN_PASSCODE_LENGTH] digits and nothing else.
     * Arabic-Indic digits are accepted and normalized before derivation, so
     * the owner can type on either keyboard layout.
     */
    fun isValidPasscode(passcode: String): Boolean {
        val normalized = normalizeDigits(passcode)
        return normalized.length >= MIN_PASSCODE_LENGTH && normalized.all { it in '0'..'9' }
    }

    /** A quick PIN is [MIN_QUICK_PIN_LENGTH]..[MAX_QUICK_PIN_LENGTH] digits and nothing else. */
    fun isValidQuickPin(pin: String): Boolean {
        val normalized = normalizeDigits(pin)
        return normalized.length in MIN_QUICK_PIN_LENGTH..MAX_QUICK_PIN_LENGTH &&
            normalized.all { it in '0'..'9' }
    }

    /** Creates a fresh verifier for [passcode] with a new random salt. Caller validates format first. */
    fun create(passcode: String): CredentialMaterial {
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        return CredentialMaterial(salt, derive(passcode, salt), CURRENT_VERSION)
    }

    /**
     * True when [passcode] matches the stored verifier. Version 0 / empty
     * material (no credential set) never verifies, and neither does an unknown
     * future version this build does not understand.
     */
    fun verify(passcode: String, salt: ByteArray, hash: ByteArray, version: Int): Boolean {
        if (version != CURRENT_VERSION || salt.isEmpty() || hash.isEmpty()) return false
        val actual = derive(passcode, salt)
        val matches = MessageDigest.isEqual(actual, hash)
        actual.fill(0)
        return matches
    }

    private fun derive(passcode: String, salt: ByteArray): ByteArray {
        val chars = normalizeDigits(passcode).toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
                ?: throw IllegalStateException("PBKDF2WithHmacSHA256 produced no key")
        } catch (e: NoSuchAlgorithmException) {
            // Fail securely: never fall back to a weaker derivation.
            throw IllegalStateException("PBKDF2WithHmacSHA256 is unavailable", e)
        } catch (e: InvalidKeySpecException) {
            throw IllegalStateException("PBKDF2WithHmacSHA256 rejected the key spec", e)
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    private fun normalizeDigits(text: String): String = buildString(text.length) {
        text.forEach { c ->
            append(
                when (c) {
                    in '٠'..'٩' -> '0' + (c - '٠')
                    in '۰'..'۹' -> '0' + (c - '۰')
                    else -> c
                },
            )
        }
    }
}
