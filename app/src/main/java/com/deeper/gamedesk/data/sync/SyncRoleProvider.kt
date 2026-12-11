package com.deeper.gamedesk.data.sync

import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.SyncState
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** This device's sync role. Absence of a sync_state row means unconfigured. */
enum class DeviceRole { PRIMARY, MIRROR }

fun SyncState?.deviceRole(): DeviceRole? = when (this?.authorityRole) {
    "PRIMARY" -> DeviceRole.PRIMARY
    "MIRROR" -> DeviceRole.MIRROR
    else -> null
}

/**
 * Centralized device-role policy: the single place that decides whether
 * this device may write business data. A MIRROR never writes — the block is
 * enforced at the repository boundary through [mirrorBlock], before any
 * database change, regardless of sync_enabled and regardless of which staff
 * member is signed in. PRIMARY and unconfigured devices are unrestricted,
 * exactly as before sync existed.
 *
 * Decisions re-read the database at check time (like AuthSessionProvider);
 * [state] is the UI snapshot, refreshed whenever sync configuration changes.
 */
class SyncRoleProvider(private val db: GameDeskDatabase) {

    private val dao = db.syncStateDao()
    private val _state = MutableStateFlow<SyncState?>(null)
    val state: StateFlow<SyncState?> = _state.asStateFlow()

    val role: DeviceRole? get() = _state.value.deviceRole()
    val isMirror: Boolean get() = role == DeviceRole.MIRROR

    suspend fun refresh() {
        _state.value = dao.get()
    }

    suspend fun currentState(): SyncState? = dao.get().also { _state.value = it }

    /** True when this device is a read-only mirror, read fresh from the DB. */
    suspend fun isMirrorNow(): Boolean = dao.get().deviceRole() == DeviceRole.MIRROR
}

/**
 * Repository gate helper, mirroring the nullable-auth pattern: a null
 * provider means the repository was constructed without sync wired (tests
 * only) and behaves as an unconfigured device. Production wiring in
 * AppContainer always passes the real provider — that wiring is the
 * enforcement. Returns the failure to return, or null when writing is allowed.
 */
suspend fun SyncRoleProvider?.mirrorBlock(): Outcome.Fail? =
    if (this != null && isMirrorNow()) Outcome.Fail(FailReason.MIRROR_READ_ONLY) else null
