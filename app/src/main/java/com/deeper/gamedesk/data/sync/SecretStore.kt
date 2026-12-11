package com.deeper.gamedesk.data.sync

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Protects the pairing shared secret at rest. The raw secret is never
 * stored: [encrypt] returns ciphertext + nonce for the sync_peer row, and
 * only [decrypt] on this device can recover it.
 */
interface SecretStore {
    /** Returns ciphertext to nonce. */
    fun encrypt(secret: ByteArray): Pair<ByteArray, ByteArray>

    fun decrypt(ciphertext: ByteArray, nonce: ByteArray): ByteArray
}

/**
 * Android Keystore-backed store: an AES-256-GCM key generated inside the
 * Keystore (never extractable) encrypts the pairing secret. If the
 * Keystore is unavailable the operation fails with
 * [SyncError.UNSUPPORTED_DEVICE] — there is no plaintext fallback.
 */
class KeystoreSecretStore(
    private val alias: String = "gamedesk_sync_secret",
) : SecretStore {

    override fun encrypt(secret: ByteArray): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ciphertext = cipher.doFinal(secret)
        return ciphertext to cipher.iv
    }

    override fun decrypt(ciphertext: ByteArray, nonce: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            key(),
            GCMParameterSpec(SyncCrypto.GCM_TAG_BITS, nonce),
        )
        return try {
            cipher.doFinal(ciphertext)
        } catch (bad: Exception) {
            throw SyncException(SyncError.IDENTITY, "stored pairing secret cannot be opened")
        }
    }

    private fun key(): SecretKey {
        try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return generator.generateKey()
        } catch (bad: Exception) {
            throw SyncException(SyncError.UNSUPPORTED_DEVICE, "Android Keystore unavailable")
        }
    }
}
