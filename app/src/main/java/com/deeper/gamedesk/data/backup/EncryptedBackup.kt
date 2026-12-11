package com.deeper.gamedesk.data.backup

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-protected backup envelope: an explicitly versioned binary wrapper
 * around the existing JSON backup payload. The payload itself (currently
 * format v5) is unchanged; the envelope version is independent of it.
 *
 * Layout (big-endian): magic "GDBKENC!" (8), envelope version (1) = 1,
 * KDF id (1) = 1 (PBKDF2-HMAC-SHA256), cipher id (1) = 1 (AES-256-GCM),
 * PBKDF2 iterations (4, unsigned), salt length (1) = 16, salt (16),
 * IV length (1) = 12, IV (12), ciphertext length (8, unsigned), ciphertext
 * including the 128-bit GCM tag. The whole 53-byte header is authenticated
 * as GCM additional authenticated data, so changing any header field fails
 * authentication. Nothing else is plaintext: no timestamps, no versions of
 * the payload or database, no table names, no shop data.
 *
 * Pure JVM, no Android APIs, synchronous CPU work — callers run it on an IO
 * dispatcher. The password is used exactly as entered (CharArray straight
 * into [PBEKeySpec], no trimming or normalization), so Arabic and emoji
 * passwords round-trip. It is never stored or logged here; callers own the
 * CharArray and clear it.
 */
object EncryptedBackup {

    const val ENVELOPE_VERSION = 1

    /** PBKDF2 iterations written on every export. */
    const val ITERATIONS = 600_000

    /**
     * Iteration counts accepted on import. Outside this range the file is
     * rejected as corrupt before any key derivation, so a crafted file
     * cannot hang a restore with a hostile count.
     */
    const val MIN_ITERATIONS = 100_000
    const val MAX_ITERATIONS = 2_000_000

    const val HEADER_SIZE = 53

    private const val KDF_ID_PBKDF2_HMAC_SHA256 = 1
    private const val CIPHER_ID_AES_256_GCM = 1
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128
    private const val TAG_BYTES = TAG_BITS / 8

    private val MAGIC = "GDBKENC!".toByteArray(Charsets.US_ASCII)

    /** Why decryption or envelope parsing refused a file. */
    enum class Error {
        /** GCM authentication failed: wrong password, or tampered data. Indistinguishable. */
        WRONG_PASSWORD_OR_TAMPERED,

        /** Structural failure: bad lengths, truncation, trailing bytes, hostile parameters. */
        CORRUPT,

        /** Unknown envelope version or algorithm identifier. Never guessed at. */
        UNSUPPORTED,
    }

    sealed interface DecryptResult {
        /** Authenticated plaintext. The caller fills it with zeros after use. */
        class Success(val plaintext: ByteArray) : DecryptResult

        data class Failure(val error: Error) : DecryptResult
    }

    /** What a picked file is, decided from its first bytes before any JSON parsing. */
    enum class Kind { PLAIN, ENCRYPTED, UNSUPPORTED, CORRUPT }

    enum class PasswordProblem { EMPTY, MISMATCH }

    /** Export-side password validation: nonempty, confirmation exactly equal. */
    fun validateNewPassword(password: String, confirmation: String): PasswordProblem? = when {
        password.isEmpty() || confirmation.isEmpty() -> PasswordProblem.EMPTY
        password != confirmation -> PasswordProblem.MISMATCH
        else -> null
    }

    /** True when [bytes] starts with the exact encrypted magic identifier. */
    fun isEncrypted(bytes: ByteArray): Boolean =
        bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    /**
     * Classifies a picked file. A file without the magic is a legacy plain
     * JSON backup. A file with the magic is never treated as JSON again:
     * unknown version/algorithms read as [Kind.UNSUPPORTED], structural
     * damage as [Kind.CORRUPT], and only a structurally sound envelope as
     * [Kind.ENCRYPTED] (authentication still happens at decrypt time).
     */
    fun classify(bytes: ByteArray): Kind {
        if (!isEncrypted(bytes)) return Kind.PLAIN
        return when (val header = parseHeader(bytes)) {
            is HeaderResult.Ok -> Kind.ENCRYPTED
            is HeaderResult.Failure -> when (header.error) {
                Error.UNSUPPORTED -> Kind.UNSUPPORTED
                else -> Kind.CORRUPT
            }
        }
    }

    /**
     * Encrypts [plaintext] under [password] with a fresh random salt and IV.
     * The complete envelope is returned; nothing is written anywhere here.
     */
    fun encrypt(plaintext: ByteArray, password: CharArray): ByteArray {
        require(password.isNotEmpty()) { "password must not be empty" }
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_SIZE)
            .put(MAGIC)
            .put(ENVELOPE_VERSION.toByte())
            .put(KDF_ID_PBKDF2_HMAC_SHA256.toByte())
            .put(CIPHER_ID_AES_256_GCM.toByte())
            .putInt(ITERATIONS)
            .put(SALT_BYTES.toByte())
            .put(salt)
            .put(IV_BYTES.toByte())
            .put(iv)
            .putLong((plaintext.size + TAG_BYTES).toLong())
            .array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(password, salt, ITERATIONS), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(header)
        val ciphertext = cipher.doFinal(plaintext)
        return header + ciphertext
    }

    /**
     * Authenticates and decrypts a complete envelope. Partial plaintext is
     * never returned: GCM authentication either succeeds for the whole file
     * or the result is a [DecryptResult.Failure].
     */
    fun decrypt(bytes: ByteArray, password: CharArray): DecryptResult {
        if (!isEncrypted(bytes)) return DecryptResult.Failure(Error.CORRUPT)
        val header = when (val parsed = parseHeader(bytes)) {
            is HeaderResult.Ok -> parsed.header
            is HeaderResult.Failure -> return DecryptResult.Failure(parsed.error)
        }
        if (password.isEmpty()) {
            return DecryptResult.Failure(Error.WRONG_PASSWORD_OR_TAMPERED)
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            deriveKey(password, header.salt, header.iterations),
            GCMParameterSpec(TAG_BITS, header.iv),
        )
        cipher.updateAAD(bytes.copyOfRange(0, HEADER_SIZE))
        return try {
            DecryptResult.Success(cipher.doFinal(bytes.copyOfRange(HEADER_SIZE, bytes.size)))
        } catch (bad: BadPaddingException) {
            // AEADBadTagException lands here: wrong password or tampered
            // header/ciphertext — GCM cannot tell which, and neither do we.
            DecryptResult.Failure(Error.WRONG_PASSWORD_OR_TAMPERED)
        } catch (bad: GeneralSecurityException) {
            DecryptResult.Failure(Error.CORRUPT)
        }
    }

    private class Header(val iterations: Int, val salt: ByteArray, val iv: ByteArray)

    private sealed interface HeaderResult {
        class Ok(val header: Header) : HeaderResult
        data class Failure(val error: Error) : HeaderResult
    }

    /**
     * Defensive header parse. Declared lengths are only ever compared
     * against the actual byte count — nothing is allocated from them.
     */
    private fun parseHeader(bytes: ByteArray): HeaderResult {
        // Version and algorithm ids sit at fixed offsets; an unknown format
        // is reported as unsupported even if the rest is also damaged,
        // because we must not guess how to parse it.
        if (bytes.size > 10) {
            val version = bytes[8].toInt() and 0xFF
            val kdfId = bytes[9].toInt() and 0xFF
            val cipherId = bytes[10].toInt() and 0xFF
            if (version != ENVELOPE_VERSION ||
                kdfId != KDF_ID_PBKDF2_HMAC_SHA256 ||
                cipherId != CIPHER_ID_AES_256_GCM
            ) {
                return HeaderResult.Failure(Error.UNSUPPORTED)
            }
        }
        if (bytes.size < HEADER_SIZE + TAG_BYTES) {
            return HeaderResult.Failure(Error.CORRUPT)
        }
        val buffer = ByteBuffer.wrap(bytes)
        val iterations = buffer.getInt(11)
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            return HeaderResult.Failure(Error.CORRUPT)
        }
        if ((bytes[15].toInt() and 0xFF) != SALT_BYTES ||
            (bytes[32].toInt() and 0xFF) != IV_BYTES
        ) {
            return HeaderResult.Failure(Error.CORRUPT)
        }
        val declaredCiphertext = buffer.getLong(45)
        val actualCiphertext = (bytes.size - HEADER_SIZE).toLong()
        if (declaredCiphertext != actualCiphertext || declaredCiphertext < TAG_BYTES) {
            // Truncated, padded with trailing bytes, or a lying length field.
            return HeaderResult.Failure(Error.CORRUPT)
        }
        return HeaderResult.Ok(
            Header(
                iterations = iterations,
                salt = bytes.copyOfRange(16, 16 + SALT_BYTES),
                iv = bytes.copyOfRange(33, 33 + IV_BYTES),
            ),
        )
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        try {
            val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
            try {
                return SecretKeySpec(keyBytes, "AES")
            } finally {
                keyBytes.fill(0)
            }
        } finally {
            spec.clearPassword()
        }
    }
}
