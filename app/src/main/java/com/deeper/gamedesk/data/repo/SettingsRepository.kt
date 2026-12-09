package com.deeper.gamedesk.data.repo

import android.util.Base64
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.SettingsDao
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.enabledMethods
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private const val PIN_ITERATIONS = 120_000
private const val PIN_KEY_BITS = 256
private const val PIN_SALT_BYTES = 16

class SettingsRepository(
    private val dao: SettingsDao,
    private val audit: AuditLogger? = null,
) {
    /** Defaults are returned until the owner saves something, so no seed row is needed. */
    fun observe(): Flow<ShopSettings> = dao.observe().map { it ?: ShopSettings() }

    suspend fun current(): ShopSettings = dao.get() ?: ShopSettings()

    suspend fun save(settings: ShopSettings) {
        dao.upsert(settings.copy(id = 1))
        audit?.log(AuditAction.SETTINGS_CHANGED, "settings", null, "shopName=${settings.shopName}")
    }

    /** The payment methods the payment dialogs may offer. Never empty by construction. */
    suspend fun enabledMethods(): List<PaymentMethod> = current().enabledMethods()

    suspend fun saveEnabledMethods(methods: List<PaymentMethod>): Outcome<Unit> {
        if (methods.isEmpty()) return Outcome.Fail(FailReason.INVALID_INPUT)
        save(current().copy(enabledPaymentMethods = methods.joinToString(",") { it.name }))
        return Outcome.Ok(Unit)
    }

    // ---- PIN -------------------------------------------------------------------------------

    /**
     * Sets or replaces the app PIN. Only a salted PBKDF2 hash is stored, never the PIN itself.
     * The PIN is exactly 4-8 digits.
     */
    suspend fun setPin(pin: String): Outcome<Unit> {
        if (!pin.matches(Regex("\\d{4,8}"))) return Outcome.Fail(FailReason.INVALID_INPUT)
        val salt = ByteArray(PIN_SALT_BYTES).also(SecureRandom()::nextBytes)
        save(
            current().copy(
                pinSalt = Base64.encodeToString(salt, Base64.NO_WRAP),
                pinHash = Base64.encodeToString(hash(pin, salt), Base64.NO_WRAP),
            ),
        )
        audit?.log(AuditAction.PIN_CHANGED, "settings", null, "set")
        return Outcome.Ok(Unit)
    }

    /** True when the entered PIN matches the stored hash. False when no PIN is set. */
    suspend fun verifyPin(pin: String): Boolean {
        val settings = current()
        val salt = settings.pinSalt ?: return false
        val expected = settings.pinHash ?: return false
        val actual = hash(pin, Base64.decode(salt, Base64.NO_WRAP))
        return MessageDigest.isEqual(actual, Base64.decode(expected, Base64.NO_WRAP))
    }

    suspend fun clearPin(pin: String): Outcome<Unit> {
        if (!verifyPin(pin)) return Outcome.Fail(FailReason.WRONG_PIN)
        save(current().copy(pinHash = null, pinSalt = null))
        audit?.log(AuditAction.PIN_CHANGED, "settings", null, "cleared")
        return Outcome.Ok(Unit)
    }

    private fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSha256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, PIN_ITERATIONS, PIN_KEY_BITS))
            .encoded
}
