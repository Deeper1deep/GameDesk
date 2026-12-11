package com.deeper.gamedesk.data.sync

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncCryptoTest {

    private fun hex(text: String): ByteArray =
        text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun hkdfMatchesRfc5869TestCase1() {
        val okm = SyncCrypto.hkdf(
            ikm = ByteArray(22) { 0x0b },
            salt = hex("000102030405060708090a0b0c"),
            info = hex("f0f1f2f3f4f5f6f7f8f9"),
            length = 42,
        )
        assertArrayEquals(
            hex(
                "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5" +
                    "bf34007208d5b887185865",
            ),
            okm,
        )
    }

    @Test
    fun hkdfMatchesRfc5869TestCase3NoSaltNoInfo() {
        val okm = SyncCrypto.hkdf(
            ikm = ByteArray(22) { 0x0b },
            salt = null,
            info = ByteArray(0),
            length = 42,
        )
        assertArrayEquals(
            hex(
                "8da4e775a563c18f715f802a063c5a31b8a1f95c5ee1879ec3454e5f3c738d" +
                    "2d9d201395faa4b61a96c8",
            ),
            okm,
        )
    }

    @Test
    fun ecdhBothPartiesDeriveSameSecret() {
        val primary = SyncCrypto.generateKeyPair()
        val mirror = SyncCrypto.generateKeyPair()
        val a = SyncCrypto.agree(
            primary,
            SyncCrypto.decodePublicKey(SyncCrypto.encodePublicKey(mirror.public)),
        )
        val b = SyncCrypto.agree(
            mirror,
            SyncCrypto.decodePublicKey(SyncCrypto.encodePublicKey(primary.public)),
        )
        assertArrayEquals(a, b)
        assertEquals(32, a.size)
    }

    @Test
    fun pairingCodeSameTranscriptSameCode() {
        val primary = SyncCrypto.generateKeyPair()
        val mirror = SyncCrypto.generateKeyPair()
        val primaryNonce = ByteArray(16) { it.toByte() }
        val mirrorNonce = ByteArray(16) { (it + 40).toByte() }
        val codeA = SyncCrypto.pairingCode(
            "primary-id", "mirror-id",
            SyncCrypto.encodePublicKey(primary.public),
            SyncCrypto.encodePublicKey(mirror.public),
            primaryNonce, mirrorNonce,
        )
        val codeB = SyncCrypto.pairingCode(
            "primary-id", "mirror-id",
            SyncCrypto.encodePublicKey(primary.public),
            SyncCrypto.encodePublicKey(mirror.public),
            primaryNonce, mirrorNonce,
        )
        assertEquals(codeA, codeB)
        assertTrue(codeA.matches(Regex("\\d{6}")))
    }

    @Test
    fun pairingCodeChangesWhenKeySubstituted() {
        val primary = SyncCrypto.generateKeyPair()
        val mirror = SyncCrypto.generateKeyPair()
        val attacker = SyncCrypto.generateKeyPair()
        val nonce = ByteArray(16) { 7 }
        val honest = SyncCrypto.pairingCode(
            "p", "m",
            SyncCrypto.encodePublicKey(primary.public),
            SyncCrypto.encodePublicKey(mirror.public),
            nonce, nonce,
        )
        val substituted = SyncCrypto.pairingCode(
            "p", "m",
            SyncCrypto.encodePublicKey(attacker.public),
            SyncCrypto.encodePublicKey(mirror.public),
            nonce, nonce,
        )
        assertNotEquals(honest, substituted)
    }

    @Test
    fun aesGcmRoundTripAndTamperRejected() {
        val key = SyncCrypto.randomBytes(32)
        val aad = "header".toByteArray()
        val (nonce, ciphertext) = SyncCrypto.encrypt(key, "snapshot".toByteArray(), aad)
        assertArrayEquals(
            "snapshot".toByteArray(),
            SyncCrypto.decrypt(key, nonce, ciphertext, aad),
        )
        val tamperedCipher = ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(Exception::class.java) {
            SyncCrypto.decrypt(key, nonce, tamperedCipher, aad)
        }
        val tamperedNonce = nonce.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(Exception::class.java) {
            SyncCrypto.decrypt(key, tamperedNonce, ciphertext, aad)
        }
        assertThrows(Exception::class.java) {
            SyncCrypto.decrypt(key, nonce, ciphertext, "other-header".toByteArray())
        }
        val tamperedTag = ciphertext.copyOf().also {
            it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte()
        }
        assertThrows(Exception::class.java) {
            SyncCrypto.decrypt(key, nonce, tamperedTag, aad)
        }
    }

    @Test
    fun canonicalJsonSortsKeysRecursivelyAndHashesStably() {
        val a = JSONObject()
            .put("b", 2)
            .put("a", JSONObject().put("y", JSONArray(listOf(1, 2))).put("x", "v"))
        val b = JSONObject()
            .put("a", JSONObject().put("x", "v").put("y", JSONArray(listOf(1, 2))))
            .put("b", 2)
        assertEquals(SyncCrypto.canonicalJson(a), SyncCrypto.canonicalJson(b))
        assertEquals(
            """{"a":{"x":"v","y":[1,2]},"b":2}""",
            SyncCrypto.canonicalJson(a),
        )
        assertEquals(
            SyncCrypto.sha256Hex(SyncCrypto.canonicalJson(a).toByteArray()),
            SyncCrypto.sha256Hex(SyncCrypto.canonicalJson(b).toByteArray()),
        )
    }

    @Test
    fun canonicalJsonKeepsIntegersExact() {
        val value = JSONObject().put("amountMinor", 9_007_199_254_740_993L)
        assertEquals(
            """{"amountMinor":9007199254740993}""",
            SyncCrypto.canonicalJson(value),
        )
    }
}
