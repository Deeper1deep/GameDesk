package com.deeper.gamedesk.data.auth

import android.content.SharedPreferences
import android.util.Base64
import com.deeper.gamedesk.data.sync.SecretStore
import org.json.JSONObject

/** How long the app may sit idle (or in the background) before it locks. */
enum class LockTimeout(val minutes: Int) {
    IMMEDIATELY(0),
    MINUTES_1(1),
    MINUTES_5(5),
    MINUTES_15(15),
    MINUTES_30(30),
    ;

    val millis: Long get() = minutes * 60_000L

    companion object {
        val DEFAULT = MINUTES_5

        fun fromMinutes(minutes: Int): LockTimeout = entries.firstOrNull { it.minutes == minutes } ?: DEFAULT
    }
}

/**
 * The persisted half of "smart session": a record that lets the app pick up where it was after the
 * process is killed, plus each employee's quick-PIN verifier and the lock timeout.
 *
 * The session record is encrypted with a non-extractable Android Keystore AES-GCM key
 * ([SecretStore]); no password, PIN or permission is in it - only which employee, which boot, and
 * when the app was last active, all of it re-validated against the database before it is trusted.
 * Anything that fails to decrypt or parse is treated as revoked (fail closed). Revoking is deleting
 * the record. Quick-PIN verifiers are salted PBKDF2 hashes, never the PIN itself, and are bound to
 * the employee's current credential so a passcode reset or a restored backup invalidates them.
 *
 * Writes use commit() so a revocation is on disk before the call returns.
 */
class QuickAccessStore(
    private val prefs: SharedPreferences,
    private val secrets: SecretStore,
) {
    data class SessionRecord(
        val staffId: Long,
        /** Credential binding at the time the session was recorded (see [QuickAccess.bindingOf]). */
        val binding: String,
        /** SystemClock.elapsedRealtime when the app was last active. */
        val lastActiveElapsed: Long,
        /** The boot that [lastActiveElapsed] belongs to. */
        val bootId: Long,
        val locked: Boolean,
    )

    class PinRecord(val salt: ByteArray, val hash: ByteArray, val version: Int, val binding: String)

    fun loadSession(): SessionRecord? {
        val raw = prefs.getString(KEY_SESSION, null) ?: return null
        return try {
            val (ct, nonce) = raw.split(".").let { Base64.decode(it[0], Base64.NO_WRAP) to Base64.decode(it[1], Base64.NO_WRAP) }
            val json = JSONObject(String(secrets.decrypt(ct, nonce), Charsets.UTF_8))
            SessionRecord(
                staffId = json.getLong("staffId"),
                binding = json.getString("binding"),
                lastActiveElapsed = json.getLong("lastActiveElapsed"),
                bootId = json.getLong("bootId"),
                locked = json.getBoolean("locked"),
            )
        } catch (unreadable: Exception) {
            clearSession()
            null
        }
    }

    /** Returns false when the record could not be stored (Keystore unavailable): nothing is persisted. */
    fun saveSession(record: SessionRecord): Boolean = try {
        val json = JSONObject()
            .put("staffId", record.staffId)
            .put("binding", record.binding)
            .put("lastActiveElapsed", record.lastActiveElapsed)
            .put("bootId", record.bootId)
            .put("locked", record.locked)
        val (ct, nonce) = secrets.encrypt(json.toString().toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString(KEY_SESSION, Base64.encodeToString(ct, Base64.NO_WRAP) + "." + Base64.encodeToString(nonce, Base64.NO_WRAP))
            .commit()
    } catch (unavailable: Exception) {
        clearSession()
        false
    }

    fun clearSession() {
        prefs.edit().remove(KEY_SESSION).commit()
    }

    var timeout: LockTimeout
        get() = LockTimeout.fromMinutes(prefs.getInt(KEY_TIMEOUT, LockTimeout.DEFAULT.minutes))
        set(value) {
            prefs.edit().putInt(KEY_TIMEOUT, value.minutes).commit()
        }

    fun loadPin(staffId: Long): PinRecord? {
        val parts = prefs.getString(pinKey(staffId), null)?.split(".") ?: return null
        if (parts.size != 4) return null
        return try {
            PinRecord(
                salt = Base64.decode(parts[0], Base64.NO_WRAP),
                hash = Base64.decode(parts[1], Base64.NO_WRAP),
                version = parts[2].toInt(),
                binding = parts[3],
            )
        } catch (bad: Exception) {
            null
        }
    }

    fun savePin(staffId: Long, record: PinRecord) {
        val value = listOf(
            Base64.encodeToString(record.salt, Base64.NO_WRAP),
            Base64.encodeToString(record.hash, Base64.NO_WRAP),
            record.version.toString(),
            record.binding,
        ).joinToString(".")
        prefs.edit().putString(pinKey(staffId), value).commit()
    }

    fun clearPin(staffId: Long) {
        prefs.edit().remove(pinKey(staffId)).commit()
    }

    /** Drops every quick PIN and the session record (backup restore, staff replaced wholesale). */
    fun clearEverything() {
        val editor = prefs.edit().remove(KEY_SESSION)
        prefs.all.keys.filter { it.startsWith(PIN_PREFIX) }.forEach { editor.remove(it) }
        editor.commit()
    }

    private fun pinKey(staffId: Long) = PIN_PREFIX + staffId

    private companion object {
        const val KEY_SESSION = "session"
        const val KEY_TIMEOUT = "timeoutMinutes"
        const val PIN_PREFIX = "pin."
    }
}
