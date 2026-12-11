package com.deeper.gamedesk.data.sync

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cryptographic primitives for device-to-device sync. Pure JVM (no Android
 * APIs) so every piece is unit-testable: HKDF-HMAC-SHA256 (RFC 5869),
 * ephemeral ECDH on P-256, the six-digit pairing authentication string,
 * AES-256-GCM frame encryption, and canonical JSON for hashing.
 *
 * Nothing here logs or persists secrets. Callers own key material and clear
 * byte arrays when finished.
 */
object SyncCrypto {

    const val GCM_TAG_BITS = 128
    const val GCM_NONCE_BYTES = 12
    const val KEY_BYTES = 32

    private val random = SecureRandom()

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also(random::nextBytes)

    // ---- HKDF-HMAC-SHA256 (RFC 5869) ----------------------------------------

    /**
     * HKDF extract+expand. [salt] null means HashLen zeros, per RFC 5869.
     * Output length must be 1..255*32.
     */
    fun hkdf(ikm: ByteArray, salt: ByteArray?, info: ByteArray, length: Int): ByteArray {
        require(length in 1..(255 * 32)) { "HKDF length out of range" }
        val effectiveSalt = salt ?: ByteArray(32)
        val prk = hmac(effectiveSalt, ikm)
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            val take = minOf(previous.size, length - offset)
            previous.copyInto(out, offset, 0, take)
            offset += take
            counter++
        }
        prk.fill(0)
        return out
    }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun sha256Hex(data: ByteArray): String =
        sha256(data).joinToString("") { "%02x".format(it) }

    // ---- ECDH P-256 ----------------------------------------------------------

    fun generateKeyPair(): KeyPair {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"), random)
        return generator.generateKeyPair()
    }

    /** X.509 SubjectPublicKeyInfo encoding, the wire form of a public key. */
    fun encodePublicKey(key: PublicKey): ByteArray = key.encoded

    fun decodePublicKey(encoded: ByteArray): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))

    /** Raw ECDH shared secret (the X coordinate). Caller clears it. */
    fun agree(keyPair: KeyPair, peerPublic: PublicKey): ByteArray {
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(keyPair.private)
        agreement.doPhase(peerPublic, true)
        return agreement.generateSecret()
    }

    /** Short fingerprint of a public key, stored with the pairing for display/audit. */
    fun publicKeyFingerprint(encoded: ByteArray): String = sha256Hex(encoded).take(16)

    // ---- Pairing derivations -------------------------------------------------

    /**
     * The six-digit short authentication string both devices display. It is
     * computed over the full pairing transcript (both device ids, both
     * public keys, both nonces) so a man-in-the-middle who substitutes a
     * key changes the code on at least one side. The code itself is never
     * transmitted.
     */
    fun pairingCode(
        primaryDeviceId: String,
        mirrorDeviceId: String,
        primaryPublicKey: ByteArray,
        mirrorPublicKey: ByteArray,
        primaryNonce: ByteArray,
        mirrorNonce: ByteArray,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("gamedesk-sync-sas-v1".toByteArray(Charsets.UTF_8))
        digest.update(primaryDeviceId.toByteArray(Charsets.UTF_8))
        digest.update(mirrorDeviceId.toByteArray(Charsets.UTF_8))
        digest.update(primaryPublicKey)
        digest.update(mirrorPublicKey)
        digest.update(primaryNonce)
        digest.update(mirrorNonce)
        val hash = digest.digest()
        val value = ((hash[0].toInt() and 0xFF) shl 24) or
            ((hash[1].toInt() and 0xFF) shl 16) or
            ((hash[2].toInt() and 0xFF) shl 8) or
            (hash[3].toInt() and 0xFF)
        // Unsigned modulo: clear the sign bit before reducing.
        return "%06d".format((value and Int.MAX_VALUE) % 1_000_000)
    }

    /** Long-term pairing secret persisted (encrypted) after a confirmed pairing. */
    fun derivePairingSecret(sharedSecret: ByteArray, primaryNonce: ByteArray, mirrorNonce: ByteArray): ByteArray =
        hkdf(
            ikm = sharedSecret,
            salt = primaryNonce + mirrorNonce,
            info = "gamedesk-sync-pairing-secret-v1".toByteArray(Charsets.UTF_8),
            length = KEY_BYTES,
        )

    /** Session key used only to prove possession during pairing confirmation. */
    fun derivePairingSessionKey(sharedSecret: ByteArray, primaryNonce: ByteArray, mirrorNonce: ByteArray): ByteArray =
        hkdf(
            ikm = sharedSecret,
            salt = primaryNonce + mirrorNonce,
            info = "gamedesk-sync-pairing-session-v1".toByteArray(Charsets.UTF_8),
            length = KEY_BYTES,
        )

    /**
     * Directional transport key for one connection: bound to both device ids
     * and the per-connection session salt exchanged in HELLO, so frames from
     * one session cannot be replayed into another.
     */
    fun deriveTransportKey(
        pairingSecret: ByteArray,
        senderDeviceId: String,
        recipientDeviceId: String,
        sessionSalt: ByteArray,
    ): ByteArray = hkdf(
        ikm = pairingSecret,
        salt = sessionSalt,
        info = "gamedesk-sync-transport-v1|$senderDeviceId|$recipientDeviceId"
            .toByteArray(Charsets.UTF_8),
        length = KEY_BYTES,
    )

    // ---- AES-256-GCM ---------------------------------------------------------

    /** Encrypts with a fresh random nonce; returns nonce to ciphertext (tag appended). */
    fun encrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray> {
        val nonce = randomBytes(GCM_NONCE_BYTES)
        return nonce to encryptWithNonce(key, nonce, plaintext, aad)
    }

    fun encryptWithNonce(
        key: ByteArray,
        nonce: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    /** Throws [javax.crypto.AEADBadTagException] when authentication fails. */
    fun decrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    // ---- Canonical JSON ------------------------------------------------------

    /**
     * Deterministic JSON rendering for hashing: object keys sorted
     * recursively, arrays in order, numbers rendered without floating point
     * (integral values as integers), strings JSON-escaped. Two logically
     * identical snapshots therefore hash identically regardless of the order
     * keys were inserted.
     */
    fun canonicalJson(value: Any?): String {
        val out = StringBuilder()
        writeCanonical(value, out)
        return out.toString()
    }

    private fun writeCanonical(value: Any?, out: StringBuilder) {
        when (value) {
            null, JSONObject.NULL -> out.append("null")
            is JSONObject -> {
                val keys = mutableListOf<String>()
                val iterator = value.keys()
                while (iterator.hasNext()) keys.add(iterator.next())
                keys.sort()
                out.append('{')
                keys.forEachIndexed { index, key ->
                    if (index > 0) out.append(',')
                    out.append(JSONObject.quote(key)).append(':')
                    writeCanonical(value.opt(key), out)
                }
                out.append('}')
            }
            is JSONArray -> {
                out.append('[')
                for (i in 0 until value.length()) {
                    if (i > 0) out.append(',')
                    writeCanonical(value.opt(i), out)
                }
                out.append(']')
            }
            is String -> out.append(JSONObject.quote(value))
            is Boolean -> out.append(if (value) "true" else "false")
            is Int, is Long, is Short, is Byte -> out.append(value.toString())
            is Number -> {
                // Money and ids are integers; a floating value here is a bug,
                // but render integral doubles stably rather than crashing.
                val asDouble = value.toDouble()
                if (asDouble == asDouble.toLong().toDouble()) {
                    out.append(asDouble.toLong().toString())
                } else {
                    out.append(asDouble.toString())
                }
            }
            else -> out.append(JSONObject.quote(value.toString()))
        }
    }

    // ---- Base64 (wire encoding for binary fields inside JSON) ----------------

    fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun unbase64(text: String): ByteArray = Base64.getDecoder().decode(text)
}
