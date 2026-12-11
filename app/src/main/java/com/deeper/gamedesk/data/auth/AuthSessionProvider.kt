package com.deeper.gamedesk.data.auth

import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.Staff
import com.deeper.gamedesk.data.db.StaffRole
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the UI needs to know about authentication right now. [permissions] is a
 * snapshot loaded at sign-in, for showing/hiding actions only — the real gate
 * is [AuthSessionProvider.isAllowed], which reads the database at check time.
 */
data class AuthState(
    val mode: AuthenticationMode = AuthenticationMode.LEGACY_PIN,
    val staffId: Long? = null,
    val staffName: String? = null,
    val roleId: Long? = null,
    val roleType: String? = null,
    val roleName: String? = null,
    val sessionId: Long? = null,
    val signedInAtWall: Long? = null,
    val permissions: Set<AppPermission> = emptySet(),
) {
    val isSignedIn: Boolean get() = staffId != null

    /** Presentation check only; repositories re-check against the database. */
    fun can(permission: AppPermission): Boolean =
        mode == AuthenticationMode.LEGACY_PIN || permission in permissions
}

/**
 * The single trusted source of "who is acting": the authentication mode and,
 * in staff mode, the signed-in staff member. Repositories ask [isAllowed]
 * immediately before a protected operation and AuditLogger asks
 * [actorStaffId] for attribution; no caller ever passes an actor id of its
 * own, so a screen cannot impersonate another employee.
 *
 * Permission decisions read the database at check time (mode, staff row,
 * session row, grant row) rather than trusting a cached snapshot, so
 * deactivating an account or editing a default/override takes effect at once. The
 * in-memory session itself is process state: a cold start begins signed out
 * and stale session rows are ended with APP_RESTART, never silently resumed.
 */
class AuthSessionProvider(private val db: GameDeskDatabase) {
    private val settings = db.settingsDao()
    private val staffDao = db.staffDao()
    private val roleDao = db.staffRoleDao()
    private val permissionDao = db.rolePermissionDao()
    private val overrideDao = db.staffPermissionOverrideDao()
    private val sessionDao = db.staffSessionDao()

    private val _state = MutableStateFlow(AuthState())
    val state: StateFlow<AuthState> = _state.asStateFlow()

    /** The persisted mode, read fresh: the settings row is the source of truth. */
    suspend fun mode(): AuthenticationMode =
        AuthenticationMode.fromStored(settings.get()?.authenticationMode)

    /** Re-reads the mode into [state] (startup, activation, restore). */
    suspend fun refreshMode() {
        val mode = mode()
        _state.value = if (mode == AuthenticationMode.LEGACY_PIN) {
            AuthState(mode = mode)
        } else {
            _state.value.copy(mode = mode)
        }
    }

    /**
     * The repository-boundary gate. Legacy mode is the implicit unrestricted
     * operator, exactly as before staff accounts existed. In staff mode a
     * missing session is denied — never read as legacy authorization — and the
     * staff row, session row and grant row are all re-read, so a deactivated
     * account or a missing permission row denies.
     */
    suspend fun isAllowed(permission: AppPermission): Boolean {
        if (mode() == AuthenticationMode.LEGACY_PIN) return true
        val current = _state.value
        val staffId = current.staffId ?: return false
        val sessionId = current.sessionId ?: return false
        val staff = staffDao.get(staffId) ?: return false
        if (!staff.isActive) return false
        val session = sessionDao.get(sessionId) ?: return false
        if (session.endedAt != null || session.staffId != staffId) return false
        return effectiveGrant(staff, permission)
    }

    /**
     * THE permission resolver, used by every enforcement point: a per-employee
     * override row wins, else the role_permissions row, else denied. Read from
     * the database on every call, so editing a default or an override takes
     * effect on the very next decision — nothing is cached.
     */
    suspend fun effectiveGrant(staff: Staff, permission: AppPermission): Boolean =
        overrideDao.isGranted(staff.id, permission.name)
            ?: permissionDao.isGranted(staff.roleId, permission.name)
            ?: false

    /** Effective permission set for one employee (UI snapshot; checks re-read). */
    suspend fun effectivePermissions(staff: Staff): Set<AppPermission> {
        val roleRows = permissionDao.forRole(staff.roleId).associate { it.permissionId to it.isGranted }
        val overrides = overrideDao.forStaff(staff.id).associate { it.permissionId to it.isGranted }
        return AppPermission.entries
            .filter { permission -> overrides[permission.name] ?: roleRows[permission.name] ?: false }
            .toSet()
    }

    /** Attribution for the audit log: the signed-in staff id, or null in legacy mode / signed out. */
    fun actorStaffId(): Long? =
        if (_state.value.mode == AuthenticationMode.STAFF_ACCOUNTS) _state.value.staffId else null

    /** Publishes a fresh sign-in (called by AuthenticationRepository inside its flow). */
    suspend fun beginSession(staff: Staff, role: StaffRole, sessionId: Long, startedAtWall: Long) {
        _state.value = AuthState(
            mode = AuthenticationMode.STAFF_ACCOUNTS,
            staffId = staff.id,
            staffName = staff.name,
            roleId = role.id,
            roleType = role.roleType,
            roleName = role.name,
            sessionId = sessionId,
            signedInAtWall = startedAtWall,
            permissions = effectivePermissions(staff),
        )
    }

    /** Drops the in-memory session (logout, deactivation of self, restore); the mode stays. */
    fun clearSession() {
        _state.value = AuthState(mode = _state.value.mode)
    }

    /**
     * Reloads the UI permission snapshot for the signed-in employee, e.g.
     * after a role default or an override changed. Decisions never wait for
     * this: [isAllowed] reads the database at check time.
     */
    suspend fun refreshPermissions() {
        val current = _state.value
        val staffId = current.staffId ?: return
        val staff = staffDao.get(staffId) ?: return
        _state.value = current.copy(
            roleId = staff.roleId,
            permissions = effectivePermissions(staff),
        )
    }
}

/**
 * Repository gate helper. A null provider means the repository was constructed
 * without the auth system wired — only tests do that, and it behaves as the
 * legacy single-operator mode. Production wiring in AppContainer always
 * passes the real provider.
 */
suspend fun AuthSessionProvider?.allowed(permission: AppPermission): Boolean =
    this?.isAllowed(permission) ?: true
