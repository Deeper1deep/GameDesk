package com.deeper.gamedesk.data.auth

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.Staff
import com.deeper.gamedesk.data.db.StaffSession
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Callbacks the authentication and staff repositories make so the persisted session stays in step. */
interface SessionHooks {
    /** A full phone + passcode sign-in succeeded. */
    suspend fun onSignedIn(staff: Staff)

    /** The employee signed out on purpose: nothing may be resumed. */
    suspend fun onSignedOut()

    /** One employee's access changed (deactivated, passcode reset): their quick PIN and session are void. */
    suspend fun onStaffRevoked(staffId: Long)

    /** Staff were replaced wholesale (backup restore) or recovery ran. */
    suspend fun onAllRevoked()
}

/** What the gate in MainActivity needs: still restoring, or locked (and whether a quick PIN can unlock). */
data class QuickAccessUi(
    val ready: Boolean = false,
    val locked: Boolean = false,
    val pinAvailable: Boolean = false,
)

/**
 * Smart session: a signed-in employee stays signed in across process death until the lock timeout
 * passes or the device reboots, then unlocks with a quick PIN instead of the full phone + passcode
 * login. It adds no second authentication system: the quick PIN is a second verifier for the same
 * employee, throttled by the same persistent [CredentialLockout], and every decision re-reads the
 * staff row (active, credential unchanged) so disabling an account, resetting its passcode or
 * restoring a backup ends any persisted access. The permission gate stays [AuthSessionProvider]:
 * while locked the in-memory session is cleared, so repositories deny everything.
 */
class QuickAccess(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val credentials: CredentialService,
    private val auth: AuthSessionProvider,
    private val store: QuickAccessStore,
    private val lockout: CredentialLockout,
) : SessionHooks {
    private val staffDao = db.staffDao()
    private val roleDao = db.staffRoleDao()
    private val sessionDao = db.staffSessionDao()
    private val mutex = Mutex()

    private val _ui = MutableStateFlow(QuickAccessUi())
    val ui: StateFlow<QuickAccessUi> = _ui.asStateFlow()

    /** Elapsed-realtime of the last sign of life while unlocked; kept in memory between persists. */
    private var lastActiveElapsed = 0L
    private var lastPersistedElapsed = 0L

    val timeout: LockTimeout get() = store.timeout

    // ---- startup ---------------------------------------------------------------------------

    /**
     * Runs once per process, after [AuthenticationRepository.onColdStart]. Resumes the previous
     * session when it is still valid, locks it when the timeout passed or the device rebooted, and
     * discards it when the employee is gone, deactivated or their credential changed.
     */
    suspend fun restore(): Unit = mutex.withLock {
        if (auth.mode() != AuthenticationMode.STAFF_ACCOUNTS) {
            store.clearSession()
            _ui.value = QuickAccessUi(ready = true)
            return
        }
        val record = store.loadSession()
        if (record == null) {
            _ui.value = QuickAccessUi(ready = true)
            return
        }
        val staff = staffDao.get(record.staffId)
        if (staff == null || !staff.isActive || bindingOf(staff) != record.binding) {
            revokeLocked(record.staffId)
            return
        }
        val rebooted = record.bootId != time.bootId()
        if (record.locked || rebooted || idleExpired(record.lastActiveElapsed)) {
            publishLocked(staff.id)
            return
        }
        resumeLocked(staff, AuditAction.SESSION_RESTORED, "after app restart")
    }

    // ---- lifecycle -------------------------------------------------------------------------

    /** The app left the foreground. With "immediately" it locks now; otherwise the idle clock starts. */
    suspend fun onBackgrounded(): Unit = mutex.withLock {
        if (!auth.state.value.isSignedIn) return
        if (store.timeout == LockTimeout.IMMEDIATELY) {
            lockLocked("background")
        } else {
            persistActivity(force = true)
        }
    }

    /** The app came back: lock if it was away longer than the timeout. */
    suspend fun onForegrounded(): Unit = mutex.withLock {
        if (!auth.state.value.isSignedIn) return
        if (idleExpired(lastActiveElapsed)) lockLocked("idle timeout") else touchLocked()
    }

    /** Periodic check while the app is open and untouched. */
    suspend fun tick(): Unit = mutex.withLock {
        if (!auth.state.value.isSignedIn) return
        if (store.timeout != LockTimeout.IMMEDIATELY && idleExpired(lastActiveElapsed)) lockLocked("idle timeout")
    }

    /** The employee touched the screen. Cheap: only memory unless enough time passed to persist. */
    fun touch() {
        if (!auth.state.value.isSignedIn) return
        lastActiveElapsed = time.elapsedMillis()
    }

    // ---- lock / unlock / switch --------------------------------------------------------------

    suspend fun lock(reason: String = "manual"): Unit = mutex.withLock { lockLocked(reason) }

    /**
     * Unlocks the locked session with the employee's quick PIN. Locked-out attempts verify nothing;
     * unknown or missing PIN records burn the same derivation, so nothing reveals which employees
     * have a PIN. The staff row is re-validated first, so a deactivated or changed account can never
     * be unlocked, with or without the right PIN.
     */
    suspend fun unlockWithPin(pin: String): Outcome<Unit> = mutex.withLock {
        val record = store.loadSession()
        if (record == null || !record.locked) return Outcome.Fail(FailReason.INVALID_STATE)
        val subject = CredentialLockout.pinSubject(record.staffId)
        if (lockout.isLocked(subject)) return Outcome.Fail(FailReason.LOCKED_OUT)
        val staff = staffDao.get(record.staffId)
        if (staff == null || bindingOf(staff) != record.binding) {
            revokeLocked(record.staffId)
            return Outcome.Fail(FailReason.INVALID_STATE)
        }
        val pinRecord = store.loadPin(staff.id)?.takeIf { it.binding == bindingOf(staff) }
        val matches = if (pinRecord == null) {
            credentials.verify(pin, DUMMY_SALT, DUMMY_HASH, CredentialService.CURRENT_VERSION)
            false
        } else {
            credentials.verify(pin, pinRecord.salt, pinRecord.hash, pinRecord.version)
        }
        if (!matches) {
            lockout.recordFailure(subject)
            return Outcome.Fail(FailReason.INVALID_CREDENTIALS)
        }
        if (!staff.isActive) {
            revokeLocked(staff.id)
            return Outcome.Fail(FailReason.INACTIVE_ACCOUNT)
        }
        lockout.recordSuccess(subject)
        resumeLocked(staff, AuditAction.SESSION_UNLOCKED, "quick PIN")
        Outcome.Ok(Unit)
    }

    /** Milliseconds until a quick-PIN attempt is allowed again for the locked employee (0 when free). */
    fun unlockLockoutRemainingMillis(): Long {
        val staffId = store.loadSession()?.staffId ?: return 0L
        return lockout.state(CredentialLockout.pinSubject(staffId)).remainingMillis
    }

    /**
     * "Switch user": ends the session (or abandons a locked one), forgets the persisted session and
     * clears the previous employee's in-memory state, so the gate shows the full sign-in.
     */
    suspend fun switchUser(): Outcome<Unit> = mutex.withLock {
        val current = auth.state.value
        val lockedRecord = store.loadSession()
        if (!current.isSignedIn && lockedRecord == null) return Outcome.Fail(FailReason.INVALID_STATE)
        val staffId = current.staffId ?: lockedRecord?.staffId
        val now = time.wallMillis()
        db.withTransaction {
            current.sessionId?.let { id ->
                val session = sessionDao.get(id)
                if (session != null && session.endedAt == null) {
                    sessionDao.update(session.copy(endedAt = now, endReason = SessionEndReason.SWITCHED.name))
                }
            }
            audit.log(
                AuditAction.USER_SWITCHED, "staff", staffId,
                "name=${current.staffName ?: staffId?.let { staffDao.get(it)?.name }}",
                actorOverride = staffId,
            )
        }
        auth.clearSession()
        store.clearSession()
        _ui.value = QuickAccessUi(ready = true)
        Outcome.Ok(Unit)
    }

    // ---- quick PIN & timeout settings -----------------------------------------------------------

    fun hasQuickPin(staff: Staff): Boolean = store.loadPin(staff.id)?.binding == bindingOf(staff)

    /**
     * Sets (or replaces) the signed-in employee's own quick PIN. Fresh authentication is required:
     * the current passcode must be entered again, under the same throttle as sign-in, so a borrowed
     * unlocked phone cannot mint a PIN.
     */
    suspend fun setQuickPin(currentPasscode: String, pin: String): Outcome<Unit> = mutex.withLock {
        val staff = currentStaffLocked() ?: return Outcome.Fail(FailReason.INVALID_STATE)
        when (val fresh = verifyFreshLocked(staff, currentPasscode)) {
            is Outcome.Fail -> return fresh
            is Outcome.Ok -> Unit
        }
        if (!credentials.isValidQuickPin(pin)) return Outcome.Fail(FailReason.INVALID_PASSCODE)
        val material = credentials.create(pin)
        store.savePin(staff.id, QuickAccessStore.PinRecord(material.salt, material.hash, material.version, bindingOf(staff)))
        lockout.recordSuccess(CredentialLockout.pinSubject(staff.id))
        audit.log(AuditAction.QUICK_PIN_SET, "staff", staff.id, "name=${staff.name}")
        Outcome.Ok(Unit)
    }

    suspend fun removeQuickPin(): Outcome<Unit> = mutex.withLock {
        val staff = currentStaffLocked() ?: return Outcome.Fail(FailReason.INVALID_STATE)
        store.clearPin(staff.id)
        audit.log(AuditAction.QUICK_PIN_REMOVED, "staff", staff.id, "name=${staff.name}")
        Outcome.Ok(Unit)
    }

    /** Owner-only, and only after re-entering the owner's passcode. */
    suspend fun setTimeout(newTimeout: LockTimeout, currentPasscode: String): Outcome<Unit> = mutex.withLock {
        val staff = currentStaffLocked() ?: return Outcome.Fail(FailReason.INVALID_STATE)
        val role = roleDao.get(staff.roleId)
        if (role?.roleType != BuiltInRoles.OWNER_TYPE) return Outcome.Fail(FailReason.UNAUTHORIZED)
        when (val fresh = verifyFreshLocked(staff, currentPasscode)) {
            is Outcome.Fail -> return fresh
            is Outcome.Ok -> Unit
        }
        val old = store.timeout
        store.timeout = newTimeout
        audit.log(
            AuditAction.LOCK_TIMEOUT_CHANGED, "settings", null,
            "lock timeout ${old.minutes}->${newTimeout.minutes} min",
        )
        Outcome.Ok(Unit)
    }

    // ---- SessionHooks --------------------------------------------------------------------------

    override suspend fun onSignedIn(staff: Staff): Unit = mutex.withLock {
        lastActiveElapsed = time.elapsedMillis()
        persistRecord(staff, locked = false)
        _ui.value = QuickAccessUi(ready = true)
    }

    override suspend fun onSignedOut(): Unit = mutex.withLock {
        store.clearSession()
        _ui.value = QuickAccessUi(ready = true)
    }

    override suspend fun onStaffRevoked(staffId: Long): Unit = mutex.withLock {
        store.clearPin(staffId)
        revokeLocked(staffId)
    }

    override suspend fun onAllRevoked(): Unit = mutex.withLock {
        store.clearEverything()
        _ui.value = QuickAccessUi(ready = true)
    }

    // ---- internals (call with the mutex held) ------------------------------------------------------

    private fun idleExpired(lastActive: Long): Boolean {
        val timeoutMillis = store.timeout.millis
        if (timeoutMillis == 0L) return true
        val idle = time.elapsedMillis() - lastActive
        // A negative idle means the monotonic clock restarted (reboot): treat as expired.
        return idle < 0 || idle >= timeoutMillis
    }

    private suspend fun currentStaffLocked(): Staff? {
        val id = auth.state.value.staffId ?: return null
        return staffDao.get(id)?.takeIf { it.isActive }
    }

    private suspend fun verifyFreshLocked(staff: Staff, passcode: String): Outcome<Unit> {
        val subject = CredentialLockout.phoneSubject(staff.normalizedPhone)
        if (lockout.isLocked(subject)) return Outcome.Fail(FailReason.LOCKED_OUT)
        val ok = credentials.verify(passcode, staff.credentialSalt, staff.credentialHash, staff.credentialVersion)
        if (!ok) {
            lockout.recordFailure(subject)
            return Outcome.Fail(FailReason.INVALID_CREDENTIALS)
        }
        lockout.recordSuccess(subject)
        return Outcome.Ok(Unit)
    }

    private suspend fun lockLocked(reason: String) {
        val current = auth.state.value
        val staffId = current.staffId ?: return
        val staff = staffDao.get(staffId)
        val now = time.wallMillis()
        db.withTransaction {
            current.sessionId?.let { id ->
                val session = sessionDao.get(id)
                if (session != null && session.endedAt == null) {
                    sessionDao.update(session.copy(endedAt = now, endReason = SessionEndReason.LOCKED.name))
                }
            }
            // Logged while the provider still holds the session, so it is attributed to this employee.
            audit.log(AuditAction.SESSION_LOCKED, "staff", staffId, "name=${current.staffName}; reason=$reason")
        }
        auth.clearSession()
        if (staff == null || !staff.isActive) {
            revokeLocked(staffId)
        } else {
            persistRecord(staff, locked = true)
            _ui.value = QuickAccessUi(ready = true, locked = true, pinAvailable = hasQuickPin(staff))
        }
    }

    private suspend fun publishLocked(staffId: Long) {
        val staff = staffDao.get(staffId)
        if (staff == null) {
            revokeLocked(staffId)
            return
        }
        persistRecord(staff, locked = true)
        auth.clearSession()
        _ui.value = QuickAccessUi(ready = true, locked = true, pinAvailable = hasQuickPin(staff))
    }

    private suspend fun resumeLocked(staff: Staff, action: String, how: String) {
        val role = roleDao.get(staff.roleId) ?: run {
            revokeLocked(staff.id)
            return
        }
        val now = time.wallMillis()
        val sessionId = db.withTransaction {
            sessionDao.endAllActive(now, SessionEndReason.SESSION_REPLACED.name)
            val id = sessionDao.insert(StaffSession(staffId = staff.id, startedAt = now, lastActivityAt = now))
            audit.log(action, "staff", staff.id, "name=${staff.name}; via=$how", actorOverride = staff.id)
            id
        }
        auth.beginSession(staff, role, sessionId, now)
        lastActiveElapsed = time.elapsedMillis()
        persistRecord(staff, locked = false)
        _ui.value = QuickAccessUi(ready = true)
    }

    private suspend fun revokeLocked(staffId: Long) {
        store.clearSession()
        if (auth.state.value.staffId == staffId) auth.clearSession()
        _ui.value = QuickAccessUi(ready = true)
    }

    private fun persistActivity(force: Boolean) {
        val staffId = auth.state.value.staffId ?: return
        val now = time.elapsedMillis()
        if (!force && now - lastPersistedElapsed < PERSIST_INTERVAL_MILLIS) return
        lastActiveElapsed = now
        // The binding was stored at sign-in; reuse it by re-reading the record rather than the DB.
        val old = store.loadSession() ?: return
        if (old.staffId != staffId) return
        store.saveSession(old.copy(lastActiveElapsed = now, bootId = time.bootId(), locked = false))
        lastPersistedElapsed = now
    }

    private fun touchLocked() = persistActivity(force = true)

    private fun persistRecord(staff: Staff, locked: Boolean) {
        val now = time.elapsedMillis()
        store.saveSession(
            QuickAccessStore.SessionRecord(
                staffId = staff.id,
                binding = bindingOf(staff),
                lastActiveElapsed = now,
                bootId = time.bootId(),
                locked = locked,
            ),
        )
        lastPersistedElapsed = now
    }

    companion object {
        private const val PERSIST_INTERVAL_MILLIS = 30_000L
        private val DUMMY_SALT = ByteArray(CredentialService.SALT_BYTES) { (it + 3).toByte() }
        private val DUMMY_HASH = ByteArray(CredentialService.KEY_BITS / 8) { (it * 5).toByte() }

        /**
         * Ties a persisted session or quick PIN to one employee's identity *and current credential*:
         * a passcode reset, a different person re-using the same row id after a restore, or an
         * imported credential all change it, which voids whatever was bound to the old value.
         */
        fun bindingOf(staff: Staff): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("${staff.id}|${staff.normalizedPhone}|${staff.createdAt}|".toByteArray())
            digest.update(staff.credentialHash)
            digest.update(staff.credentialSalt)
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
