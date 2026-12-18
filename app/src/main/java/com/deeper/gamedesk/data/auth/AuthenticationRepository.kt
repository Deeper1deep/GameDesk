package com.deeper.gamedesk.data.auth

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
import com.deeper.gamedesk.data.db.Staff
import com.deeper.gamedesk.data.db.StaffSession
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.SettingsRepository

/**
 * Staff authentication: activation, sign-in, sign-out, cold-start session
 * cleanup and owner recovery. The shared PIN remains stored throughout: it
 * gates activation, and afterwards it is an owner-only recovery route — it
 * never authenticates an ordinary staff session and never unlocks ordinary
 * screens in staff mode. PIN verification here shares the lock screen's
 * brute-force throttle ([PinLockout]).
 */
class AuthenticationRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val credentials: CredentialService,
    private val settings: SettingsRepository,
    private val auth: AuthSessionProvider,
    private val pinLockout: PinLockout? = null,
    private val syncPolicy: SyncRoleProvider? = null,
    private val credentialLockout: CredentialLockout? = null,
) {
    /** Keeps the persisted smart session in step with sign-in/out (set by the container). */
    @Volatile
    var sessionHooks: SessionHooks? = null

    private val staffDao = db.staffDao()
    private val roleDao = db.staffRoleDao()
    private val sessionDao = db.staffSessionDao()
    private val settingsDao = db.settingsDao()

    /**
     * Cold process start: refresh the mode and, in staff mode, end any session
     * row a killed process left active. The in-memory state starts signed out,
     * so a fresh sign-in is always required — a database row is never treated
     * as proof someone is still authenticated.
     */
    suspend fun onColdStart() {
        seedMissingPermissionRows()
        auth.refreshMode()
        if (auth.mode() == AuthenticationMode.STAFF_ACCOUNTS) {
            db.withTransaction {
                sessionDao.endAllActive(time.wallMillis(), SessionEndReason.APP_RESTART.name)
            }
        }
    }

    /**
     * Gives every built-in role a row for every permission in the catalogue. A permission added by
     * an app update (e.g. station/supplier management) has no row on an existing database, and a
     * missing row means denied — so without this a manager would silently lose access after the
     * update. INSERT OR IGNORE: rows that already exist (including an owner-edited matrix) are never
     * touched, and no schema migration or user-data change is involved.
     */
    private suspend fun seedMissingPermissionRows() {
        db.withTransaction {
            val sqlite = db.openHelper.writableDatabase
            StaffSeed.statements().forEach(sqlite::execSQL)
        }
    }

    /**
     * Activates staff accounts atomically: verifies the existing shared PIN
     * (when one is set), creates — or adopts — the first owner account, and
     * flips the mode. The owner must then sign in with the new credentials;
     * no session is started here. The first account is always an OWNER.
     *
     * Adoption: staff rows can already exist in legacy mode (restored from a
     * backup, credentials never exported). If an active owner row exists, this
     * sets its name, phone and credential instead of creating a duplicate
     * owner. If no PIN is set yet, activation proceeds without PIN
     * verification and recovery stays unavailable until the owner sets a PIN
     * from settings (gated by MANAGE_STAFF there).
     */
    suspend fun activate(
        currentPin: String?,
        name: String,
        phone: String,
        passcode: String,
    ): Outcome<Long> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (auth.mode() != AuthenticationMode.LEGACY_PIN) {
            return Outcome.Fail(FailReason.INVALID_STATE)
        }
        if (settings.current().pinHash != null) {
            if (!verifyPinThrottled(currentPin.orEmpty())) {
                return Outcome.Fail(FailReason.WRONG_PIN)
            }
        }
        if (name.isBlank()) return Outcome.Fail(FailReason.INVALID_INPUT)
        if (!PhoneNumbers.isValid(phone)) return Outcome.Fail(FailReason.INVALID_PHONE)
        if (!credentials.isValidPasscode(passcode) ||
            PhoneNumbers.normalize(passcode) == PhoneNumbers.normalize(phone)
        ) {
            return Outcome.Fail(FailReason.INVALID_PASSCODE)
        }
        val ownerRole = roleDao.byType(BuiltInRoles.OWNER_TYPE)
            ?: return Outcome.Fail(FailReason.INVALID_STATE)
        val normalized = PhoneNumbers.normalize(phone)
        val material = credentials.create(passcode)
        val now = time.wallMillis()
        val outcome = try {
            db.withTransaction<Outcome<Long>> {
                val byPhone = staffDao.byNormalizedPhone(normalized)
                val activeOwners = staffDao.activeWithRole(ownerRole.id)
                val adopt = when {
                    byPhone != null && byPhone.roleId == ownerRole.id -> byPhone
                    byPhone != null -> return@withTransaction Outcome.Fail(FailReason.DUPLICATE_PHONE)
                    activeOwners.isNotEmpty() -> activeOwners.first()
                    else -> null
                }
                val ownerId = if (adopt != null) {
                    staffDao.update(
                        adopt.copy(
                            name = name.trim(),
                            phone = phone.trim(),
                            normalizedPhone = normalized,
                            credentialSalt = material.salt,
                            credentialHash = material.hash,
                            credentialVersion = material.version,
                            isActive = true,
                            deactivatedAt = null,
                            updatedAt = now,
                        ),
                    )
                    adopt.id
                } else {
                    staffDao.insert(
                        Staff(
                            name = name.trim(),
                            phone = phone.trim(),
                            normalizedPhone = normalized,
                            roleId = ownerRole.id,
                            credentialSalt = material.salt,
                            credentialHash = material.hash,
                            credentialVersion = material.version,
                            isActive = true,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    )
                }
                val current = settingsDao.get() ?: com.deeper.gamedesk.data.db.ShopSettings()
                settingsDao.upsert(
                    current.copy(authenticationMode = AuthenticationMode.STAFF_ACCOUNTS.name),
                )
                audit.log(
                    AuditAction.STAFF_MODE_ACTIVATED, "staff", ownerId,
                    "name=${name.trim()}",
                )
                Outcome.Ok(ownerId)
            }
        } catch (conflict: SQLiteConstraintException) {
            Outcome.Fail(FailReason.DUPLICATE_PHONE)
        }
        if (outcome is Outcome.Ok) {
            auth.clearSession()
            auth.refreshMode()
        }
        return outcome
    }

    /**
     * Signs in with phone + passcode. Unknown phone and wrong passcode are
     * indistinguishable (same failure, and a dummy derivation keeps the timing
     * alike); an inactive account is only revealed after its passcode checks
     * out. On success any previous active session ends (SESSION_REPLACED) and
     * the new one starts, in one transaction.
     */
    suspend fun signIn(phone: String, passcode: String): Outcome<Unit> {
        if (auth.mode() != AuthenticationMode.STAFF_ACCOUNTS) {
            return Outcome.Fail(FailReason.INVALID_STATE)
        }
        val normalizedPhone = PhoneNumbers.normalize(phone)
        // Throttle per phone number whether or not it is registered, so neither the lockout nor
        // the timing of a refused attempt reveals which numbers have accounts. A locked-out
        // attempt verifies nothing.
        val subject = CredentialLockout.phoneSubject(normalizedPhone)
        val lockout = credentialLockout
        if (lockout != null && lockout.isLocked(subject)) return Outcome.Fail(FailReason.LOCKED_OUT)
        val staff = staffDao.byNormalizedPhone(normalizedPhone)
        if (staff == null) {
            // Burn the same derivation a real verification would, so response
            // time does not reveal whether the number is registered.
            credentials.verify(passcode, DUMMY_SALT, DUMMY_HASH, CredentialService.CURRENT_VERSION)
            lockout?.recordFailure(subject)
            return Outcome.Fail(FailReason.INVALID_CREDENTIALS)
        }
        val verified = credentials.verify(
            passcode, staff.credentialSalt, staff.credentialHash, staff.credentialVersion,
        )
        if (!verified) {
            lockout?.recordFailure(subject)
            return Outcome.Fail(FailReason.INVALID_CREDENTIALS)
        }
        if (!staff.isActive) return Outcome.Fail(FailReason.INACTIVE_ACCOUNT)
        val role = roleDao.get(staff.roleId) ?: return Outcome.Fail(FailReason.INVALID_STATE)
        val now = time.wallMillis()
        val sessionId = db.withTransaction {
            sessionDao.endAllActive(now, SessionEndReason.SESSION_REPLACED.name)
            val id = sessionDao.insert(
                StaffSession(staffId = staff.id, startedAt = now, lastActivityAt = now),
            )
            staffDao.update(staff.copy(lastSignedInAt = now, updatedAt = now))
            audit.log(
                AuditAction.STAFF_SIGNED_IN, "staff", staff.id,
                "name=${staff.name}; role=${role.roleType}",
                actorOverride = staff.id,
            )
            id
        }
        // Only a fully authenticated sign-in clears the counter.
        lockout?.recordSuccess(subject)
        auth.beginSession(staff, role, sessionId, now)
        sessionHooks?.onSignedIn(staff)
        return Outcome.Ok(Unit)
    }

    /** Milliseconds until sign-in for [phone] is allowed again (0 when not locked). */
    fun signInLockoutRemainingMillis(phone: String): Long =
        credentialLockout?.state(CredentialLockout.phoneSubject(PhoneNumbers.normalize(phone)))
            ?.remainingMillis ?: 0L

    /** Ends the current session and clears the in-memory state. */
    suspend fun signOut(): Outcome<Unit> {
        val current = auth.state.value
        val sessionId = current.sessionId ?: return Outcome.Fail(FailReason.INVALID_STATE)
        val now = time.wallMillis()
        db.withTransaction {
            val session = sessionDao.get(sessionId)
            if (session != null && session.endedAt == null) {
                sessionDao.update(
                    session.copy(endedAt = now, endReason = SessionEndReason.LOGOUT.name),
                )
            }
            // Logged while the provider still holds the session, so the entry
            // is attributed to the staff member signing out.
            audit.log(AuditAction.STAFF_SIGNED_OUT, "staff", current.staffId, "name=${current.staffName}")
        }
        auth.clearSession()
        sessionHooks?.onSignedOut()
        return Outcome.Ok(Unit)
    }

    /**
     * Owner recovery: the original shared PIN restores access to an OWNER
     * account (identified by [phone]) by setting a new passcode. It cannot
     * elevate a manager or cashier, it ends every session, and the owner signs
     * in normally afterwards. Unavailable when no PIN was ever set.
     */
    suspend fun recoverOwner(phone: String, pin: String, newPasscode: String): Outcome<Unit> {
        if (auth.mode() != AuthenticationMode.STAFF_ACCOUNTS) {
            return Outcome.Fail(FailReason.INVALID_STATE)
        }
        if (settings.current().pinHash == null) return Outcome.Fail(FailReason.WRONG_PIN)
        if (!verifyPinThrottled(pin)) return Outcome.Fail(FailReason.WRONG_PIN)
        val staff = staffDao.byNormalizedPhone(PhoneNumbers.normalize(phone))
        val ownerRole = roleDao.byType(BuiltInRoles.OWNER_TYPE)
        if (staff == null || ownerRole == null || staff.roleId != ownerRole.id || !staff.isActive) {
            return Outcome.Fail(FailReason.INVALID_CREDENTIALS)
        }
        if (!credentials.isValidPasscode(newPasscode) ||
            PhoneNumbers.normalize(newPasscode) == staff.normalizedPhone
        ) {
            return Outcome.Fail(FailReason.INVALID_PASSCODE)
        }
        val material = credentials.create(newPasscode)
        val now = time.wallMillis()
        db.withTransaction {
            staffDao.update(
                staff.copy(
                    credentialSalt = material.salt,
                    credentialHash = material.hash,
                    credentialVersion = material.version,
                    updatedAt = now,
                ),
            )
            sessionDao.endAllActive(now, SessionEndReason.RECOVERY.name)
            audit.log(
                AuditAction.OWNER_RECOVERED, "staff", staff.id,
                "name=${staff.name}",
                actorOverride = staff.id,
            )
        }
        auth.clearSession()
        sessionHooks?.onStaffRevoked(staff.id)
        return Outcome.Ok(Unit)
    }

    /** PIN check under the lock screen's throttle: locked-out attempts verify nothing. */
    private suspend fun verifyPinThrottled(pin: String): Boolean {
        val lockout = pinLockout
        if (lockout != null && lockout.isLocked()) return false
        return if (settings.verifyPin(pin)) {
            lockout?.recordSuccess()
            true
        } else {
            lockout?.recordFailure()
            false
        }
    }

    private companion object {
        // Fixed dummy verifier for timing-equalized unknown-phone sign-ins.
        val DUMMY_SALT = ByteArray(CredentialService.SALT_BYTES) { it.toByte() }
        val DUMMY_HASH = ByteArray(CredentialService.KEY_BITS / 8) { (it * 7).toByte() }
    }
}
