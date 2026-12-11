package com.deeper.gamedesk.data.backup

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Envelope codec tests at full production parameters (600,000 PBKDF2
 * iterations — deliberately not weakened for tests). Pure JVM: no Android,
 * no Robolectric.
 */
class EncryptedBackupTest {

    private val payload =
        """{"app":"gamedesk","formatVersion":5,"customers":[{"phone":"01001234567"}]}"""
            .toByteArray(Charsets.UTF_8)

    private fun encrypt(
        plaintext: ByteArray = payload,
        password: String = "correct horse",
    ): ByteArray = EncryptedBackup.encrypt(plaintext, password.toCharArray())

    private fun decryptError(bytes: ByteArray, password: String = "correct horse") =
        when (val result = EncryptedBackup.decrypt(bytes, password.toCharArray())) {
            is EncryptedBackup.DecryptResult.Success ->
                fail("expected decryption to fail").let { null }
            is EncryptedBackup.DecryptResult.Failure -> result.error
        }

    private fun decryptOk(bytes: ByteArray, password: String = "correct horse"): ByteArray =
        when (val result = EncryptedBackup.decrypt(bytes, password.toCharArray())) {
            is EncryptedBackup.DecryptResult.Success -> result.plaintext
            is EncryptedBackup.DecryptResult.Failure ->
                fail("expected decryption to succeed, got ${result.error}").let { ByteArray(0) }
        }

    @Test
    fun roundTripReproducesExactBytes() {
        val envelope = encrypt()
        assertEquals(EncryptedBackup.Kind.ENCRYPTED, EncryptedBackup.classify(envelope))
        assertArrayEquals(payload, decryptOk(envelope))
    }

    @Test
    fun envelopeLayoutMatchesSpec() {
        val envelope = encrypt()
        assertEquals("GDBKENC!", envelope.copyOfRange(0, 8).toString(Charsets.US_ASCII))
        assertEquals(1, envelope[8].toInt())
        assertEquals(1, envelope[9].toInt())
        assertEquals(1, envelope[10].toInt())
        assertEquals(600_000, ByteBuffer.wrap(envelope).getInt(11))
        assertEquals(16, envelope[15].toInt())
        assertEquals(12, envelope[32].toInt())
        assertEquals(
            (payload.size + 16).toLong(),
            ByteBuffer.wrap(envelope).getLong(45),
        )
        assertEquals(53 + payload.size + 16, envelope.size)
    }

    @Test
    fun wrongPasswordFailsAuthentication() {
        val envelope = encrypt()
        assertEquals(
            EncryptedBackup.Error.WRONG_PASSWORD_OR_TAMPERED,
            decryptError(envelope, password = "wrong horse"),
        )
    }

    @Test
    fun tamperedCiphertextFailsAuthentication() {
        val envelope = encrypt()
        envelope[envelope.lastIndex] = (envelope[envelope.lastIndex].toInt() xor 1).toByte()
        assertEquals(
            EncryptedBackup.Error.WRONG_PASSWORD_OR_TAMPERED,
            decryptError(envelope),
        )
    }

    @Test
    fun tamperedSaltFailsAuthentication() {
        val envelope = encrypt()
        envelope[16] = (envelope[16].toInt() xor 1).toByte()
        assertEquals(
            EncryptedBackup.Error.WRONG_PASSWORD_OR_TAMPERED,
            decryptError(envelope),
        )
    }

    @Test
    fun tamperedIvFailsAuthentication() {
        val envelope = encrypt()
        envelope[33] = (envelope[33].toInt() xor 1).toByte()
        assertEquals(
            EncryptedBackup.Error.WRONG_PASSWORD_OR_TAMPERED,
            decryptError(envelope),
        )
    }

    @Test
    fun tamperedIterationCountWithinRangeFailsAuthentication() {
        val envelope = encrypt()
        // 600,000 -> 600,001: inside the supported range, so this reaches
        // key derivation and must fail authentication (header is AAD).
        ByteBuffer.wrap(envelope).putInt(11, 600_001)
        assertEquals(
            EncryptedBackup.Error.WRONG_PASSWORD_OR_TAMPERED,
            decryptError(envelope),
        )
    }

    @Test
    fun truncatedHeaderIsCorrupt() {
        val envelope = encrypt()
        val truncated = envelope.copyOfRange(0, 30)
        assertEquals(EncryptedBackup.Kind.CORRUPT, EncryptedBackup.classify(truncated))
        assertEquals(EncryptedBackup.Error.CORRUPT, decryptError(truncated))
    }

    @Test
    fun truncatedCiphertextIsCorrupt() {
        val envelope = encrypt()
        val truncated = envelope.copyOfRange(0, envelope.size - 8)
        assertEquals(EncryptedBackup.Kind.CORRUPT, EncryptedBackup.classify(truncated))
        assertEquals(EncryptedBackup.Error.CORRUPT, decryptError(truncated))
    }

    @Test
    fun unsupportedEnvelopeVersionIsRejected() {
        val envelope = encrypt()
        envelope[8] = 2
        assertEquals(EncryptedBackup.Kind.UNSUPPORTED, EncryptedBackup.classify(envelope))
        assertEquals(EncryptedBackup.Error.UNSUPPORTED, decryptError(envelope))
    }

    @Test
    fun unsupportedAlgorithmIdsAreRejected() {
        val badKdf = encrypt()
        badKdf[9] = 9
        assertEquals(EncryptedBackup.Error.UNSUPPORTED, decryptError(badKdf))
        val badCipher = encrypt()
        badCipher[10] = 9
        assertEquals(EncryptedBackup.Error.UNSUPPORTED, decryptError(badCipher))
    }

    @Test
    fun arabicPasswordRoundTrips() {
        val password = "كلمة سر المحل ١٢٣"
        val envelope = encrypt(password = password)
        assertArrayEquals(payload, decryptOk(envelope, password))
        assertEquals(
            EncryptedBackup.Error.WRONG_PASSWORD_OR_TAMPERED,
            decryptError(envelope, password = "كلمة سر المحل 123"),
        )
    }

    @Test
    fun emojiPasswordRoundTrips() {
        // Supplementary-plane characters (surrogate pairs) must survive intact.
        val password = "🎮🔐🕹️pass"
        val envelope = encrypt(password = password)
        assertArrayEquals(payload, decryptOk(envelope, password))
    }

    @Test
    fun emptyPasswordIsRejected() {
        assertEquals(
            EncryptedBackup.PasswordProblem.EMPTY,
            EncryptedBackup.validateNewPassword("", ""),
        )
        assertEquals(
            EncryptedBackup.PasswordProblem.EMPTY,
            EncryptedBackup.validateNewPassword("secret", ""),
        )
        try {
            EncryptedBackup.encrypt(payload, CharArray(0))
            fail("encrypting with an empty password must throw")
        } catch (expected: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun confirmationMismatchIsRejected() {
        assertEquals(
            EncryptedBackup.PasswordProblem.MISMATCH,
            EncryptedBackup.validateNewPassword("secret", "secreT"),
        )
        assertEquals(
            EncryptedBackup.PasswordProblem.MISMATCH,
            EncryptedBackup.validateNewPassword("secret ", "secret"),
        )
        assertEquals(null, EncryptedBackup.validateNewPassword("secret", "secret"))
    }

    @Test
    fun freshSaltAndIvPerExport() {
        val first = encrypt()
        val second = encrypt()
        assertFalse(first.copyOfRange(16, 32).contentEquals(second.copyOfRange(16, 32)))
        assertFalse(first.copyOfRange(33, 45).contentEquals(second.copyOfRange(33, 45)))
        assertFalse(first.contentEquals(second))
    }

    @Test
    fun emptyPayloadRoundTrips() {
        val envelope = encrypt(plaintext = ByteArray(0))
        assertEquals(53 + 16, envelope.size)
        assertArrayEquals(ByteArray(0), decryptOk(envelope))
    }

    @Test
    fun malformedDeclaredLengthsAreCorrupt() {
        val hugeLength = encrypt()
        ByteBuffer.wrap(hugeLength).putLong(45, Long.MAX_VALUE)
        assertEquals(EncryptedBackup.Error.CORRUPT, decryptError(hugeLength))

        val negativeLength = encrypt()
        ByteBuffer.wrap(negativeLength).putLong(45, -1L)
        assertEquals(EncryptedBackup.Error.CORRUPT, decryptError(negativeLength))

        val shortLength = encrypt()
        ByteBuffer.wrap(shortLength).putLong(45, 8L)
        assertEquals(EncryptedBackup.Error.CORRUPT, decryptError(shortLength))
    }

    @Test
    fun wrongSaltOrIvLengthBytesAreCorrupt() {
        val badSalt = encrypt()
        badSalt[15] = 8
        assertEquals(EncryptedBackup.Error.CORRUPT, decryptError(badSalt))

        val badIv = encrypt()
        badIv[32] = 16
        assertEquals(EncryptedBackup.Error.CORRUPT, decryptError(badIv))
    }

    @Test
    fun iterationCountOutsideSupportedRangeIsCorrupt() {
        val tooFew = encrypt()
        ByteBuffer.wrap(tooFew).putInt(11, 1)
        assertEquals(EncryptedBackup.Error.CORRUPT, decryptError(tooFew))

        val tooMany = encrypt()
        ByteBuffer.wrap(tooMany).putInt(11, Int.MAX_VALUE)
        assertEquals(EncryptedBackup.Error.CORRUPT, decryptError(tooMany))
    }

    @Test
    fun trailingBytesAreCorrupt() {
        val envelope = encrypt() + byteArrayOf(0)
        assertEquals(EncryptedBackup.Kind.CORRUPT, EncryptedBackup.classify(envelope))
        assertEquals(EncryptedBackup.Error.CORRUPT, decryptError(envelope))
    }

    @Test
    fun noPlaintextLeakage() {
        val envelope = encrypt()
        val asText = envelope.toString(Charsets.ISO_8859_1)
        assertFalse(asText.contains("01001234567"))
        assertFalse(asText.contains("gamedesk"))
        assertFalse(asText.contains("formatVersion"))
        assertFalse(asText.contains("customers"))
    }

    @Test
    fun detectionDistinguishesPlainFromEncrypted() {
        assertEquals(EncryptedBackup.Kind.PLAIN, EncryptedBackup.classify(payload))
        assertFalse(EncryptedBackup.isEncrypted(payload))
        assertTrue(EncryptedBackup.isEncrypted(encrypt()))
        // A file that merely resembles the magic is still plain JSON territory.
        assertEquals(
            EncryptedBackup.Kind.PLAIN,
            EncryptedBackup.classify("{\"app\":\"GDBKENC!\"}".toByteArray(Charsets.UTF_8)),
        )
    }
}
