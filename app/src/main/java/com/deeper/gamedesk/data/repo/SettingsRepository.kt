package com.deeper.gamedesk.data.repo

import android.util.Base64
import androidx.room.withTransaction
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.AuthenticationMode
import com.deeper.gamedesk.data.auth.allowed
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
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

/** A settings row is invalid when its money is negative or its method list names an unknown method. */
private fun ShopSettings.isValid(): Boolean =
    minimumChargeMinor >= 0 &&
        (defaultHourlyRateMinor == null || defaultHourlyRateMinor >= 0) &&
        (enabledPaymentMethods == null || enabledPaymentMethods.split(',').all { token ->
            PaymentMethod.entries.any { it.name == token.trim() }
        })

class SettingsRepository(
    private val db: GameDeskDatabase,
    private val audit: AuditLogger? = null,
    private val auth: AuthSessionProvider? = null,
    private val syncPolicy: SyncRoleProvider? = null,
) {
    private val dao: SettingsDao = db.settingsDao()

    /** Defaults are returned until the owner saves something, so no seed row is needed. */
    fun observe(): Flow<ShopSettings> = dao.observe().map { it ?: ShopSettings() }

    suspend fun current(): ShopSettings = dao.get() ?: ShopSettings()

    /**
     * Saves the settings and audits the change in one transaction: either both are written
     * or neither is. Invalid settings (negative money, unknown payment method) are refused
     * and nothing is written.
     *
     * The PIN material and the authentication mode are NOT writable through here:
     * they are preserved from the stored row whatever the caller passes, so a
     * settings save can never clear the recovery PIN or flip the auth mode.
     * PIN changes go through [setPin]/[clearPin]; the mode flips only through
     * staff activation.
     */
    suspend fun save(settings: ShopSettings): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!settings.isValid()) return Outcome.Fail(FailReason.INVALID_INPUT)
        val stored = current()
        return saveInternal(
            settings.copy(
                pinHash = stored.pinHash,
                pinSalt = stored.pinSalt,
                authenticationMode = stored.authenticationMode,
            ),
        )
    }

    private suspend fun saveInternal(settings: ShopSettings): Outcome<Unit> {
        if (!settings.isValid()) return Outcome.Fail(FailReason.INVALID_INPUT)
        db.withTransaction {
            dao.upsert(settings.copy(id = 1))
            audit?.log(AuditAction.SETTINGS_CHANGED, "settings", null, "shopName=${settings.shopName}")
        }
        return Outcome.Ok(Unit)
    }

    /** The payment methods the payment dialogs may offer. Never empty by construction. */
    suspend fun enabledMethods(): List<PaymentMethod> = current().enabledMethods()

    suspend fun saveEnabledMethods(methods: List<PaymentMethod>): Outcome<Unit> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (methods.isEmpty()) return Outcome.Fail(FailReason.INVALID_INPUT)
        return save(current().copy(enabledPaymentMethods = methods.joinToString(",") { it.name }))
    }

    // ---- PIN -------------------------------------------------------------------------------

    /**
     * Sets or replaces the app PIN. Only a salted PBKDF2 hash is stored, never the PIN itself.
     * The PIN is exactly 4-8 digits.
     *
     * Re-authentication is enforced here, not only in the UI: when a PIN is already set,
     * [oldPin] must match it, or the change is refused with [FailReason.WRONG_PIN] and the
     * stored hash is untouched. When no PIN is set yet, [oldPin] is not needed and is
     * ignored — that is the first-time setup path. A caller that only checks the PIN in
     * the UI cannot bypass this: the repository is the check.
     */
    suspend fun setPin(oldPin: String?, pin: String): Outcome<Unit> {
        // In staff mode the shared PIN is the owner-recovery route: only a
        // MANAGE_STAFF holder (the owner) may set or change it, or a cashier
        // could plant a PIN and recover into the owner account.
        if (!auth.allowed(AppPermission.MANAGE_STAFF)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        if (!pin.matches(Regex("\\d{4,8}"))) return Outcome.Fail(FailReason.INVALID_INPUT)
        if (current().pinHash != null && !verifyPin(oldPin ?: "")) return Outcome.Fail(FailReason.WRONG_PIN)
        val salt = ByteArray(PIN_SALT_BYTES).also(SecureRandom()::nextBytes)
        val saved = saveInternal(
            current().copy(
                pinSalt = Base64.encodeToString(salt, Base64.NO_WRAP),
                pinHash = Base64.encodeToString(hash(pin, salt), Base64.NO_WRAP),
            ),
        )
        if (saved is Outcome.Fail) return saved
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
        if (!auth.allowed(AppPermission.MANAGE_STAFF)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        // In staff mode the PIN must remain stored: it is the only recovery
        // route if the owner forgets their passcode.
        if (AuthenticationMode.fromStored(current().authenticationMode) ==
            AuthenticationMode.STAFF_ACCOUNTS
        ) {
            return Outcome.Fail(FailReason.INVALID_STATE)
        }
        if (!verifyPin(pin)) return Outcome.Fail(FailReason.WRONG_PIN)
        val saved = saveInternal(current().copy(pinHash = null, pinSalt = null))
        if (saved is Outcome.Fail) return saved
        audit?.log(AuditAction.PIN_CHANGED, "settings", null, "cleared")
        return Outcome.Ok(Unit)
    }

    private fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSha256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, PIN_ITERATIONS, PIN_KEY_BITS))
            .encoded
}
