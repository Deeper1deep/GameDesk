package com.deeper.gamedesk.ui.sync

import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.SyncPeer
import com.deeper.gamedesk.data.db.SyncState
import com.deeper.gamedesk.data.sync.DeviceRole
import com.deeper.gamedesk.data.sync.DiscoveredPrimary
import com.deeper.gamedesk.data.sync.SyncError
import com.deeper.gamedesk.data.sync.SyncException
import com.deeper.gamedesk.data.sync.SyncStatus
import com.deeper.gamedesk.ui.common.ActionViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SyncUiState(
    val config: SyncState? = null,
    val peers: List<SyncPeer> = emptyList(),
    val status: SyncStatus = SyncStatus(),
    /** Mirror data diverged; the overwrite confirmation dialog is showing. */
    val awaitingOverwriteConfirm: Boolean = false,
)

/**
 * Sync settings state. All operations delegate to SyncManager; typed
 * [SyncError]s map to the spec's Arabic messages. Pairing/sync run in
 * viewModelScope so leaving the screen cancels discovery, while the
 * primary's server lives in the app scope.
 */
class SyncViewModel(private val container: AppContainer) : ActionViewModel() {

    private val sync = container.sync
    private val _awaitingOverwrite = MutableStateFlow(false)
    private var pendingSyncTarget: DiscoveredPrimary? = null

    val state: StateFlow<SyncUiState> = combine(
        sync.config,
        sync.peers(),
        sync.status,
        _awaitingOverwrite,
    ) { config, peers, status, awaiting ->
        SyncUiState(config, peers, status, awaiting)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncUiState())

    init {
        viewModelScope.launch { sync.refresh() }
    }

    fun configure(role: DeviceRole, label: String) = guarded {
        runSync { sync.configure(role, label) }
    }

    fun renameDevice(label: String) = guarded {
        runSync { sync.renameDevice(label) }
    }

    fun setEnabled(enabled: Boolean) = guarded {
        runSync { sync.setSyncEnabled(enabled) }
    }

    fun beginPairing() {
        sync.beginPairingSession()
    }

    fun cancelPairing() {
        sync.confirmPairing(false)
        sync.endPairingSession()
    }

    fun confirmPairing(matches: Boolean) {
        sync.confirmPairing(matches)
    }

    fun startDiscovery() = sync.startDiscovery()

    fun stopDiscovery() = sync.stopDiscovery()

    fun pairWith(primary: DiscoveredPrimary) {
        val host = primary.host ?: return
        viewModelScope.launch {
            runSync {
                sync.stopDiscovery()
                sync.pairWith(host, primary.port)
                notify(R.string.sync_paired_success)
            }
        }
    }

    fun syncNow(primary: DiscoveredPrimary) {
        val host = primary.host ?: return
        pendingSyncTarget = primary
        viewModelScope.launch {
            try {
                sync.stopDiscovery()
                sync.syncNow(host, primary.port, overwriteConfirmed = false)
                notify(R.string.sync_success)
            } catch (diverged: SyncException) {
                if (diverged.error == SyncError.DIVERGED) {
                    _awaitingOverwrite.value = true
                } else {
                    notify(diverged.error.messageRes())
                }
            }
        }
    }

    fun confirmOverwrite() {
        val target = pendingSyncTarget ?: return
        val host = target.host ?: return
        _awaitingOverwrite.value = false
        viewModelScope.launch {
            runSync {
                sync.syncNow(host, target.port, overwriteConfirmed = true)
                notify(R.string.sync_success)
            }
        }
    }

    fun cancelOverwrite() {
        _awaitingOverwrite.value = false
        pendingSyncTarget = null
    }

    fun unpair(peerDeviceId: String) = guarded {
        runSync { sync.unpair(peerDeviceId) }
    }

    fun returnToPrimary() = guarded {
        runSync { sync.returnToPrimary() }
    }

    override fun onCleared() {
        sync.stopDiscovery()
        super.onCleared()
    }

    private suspend fun runSync(block: suspend () -> Unit) {
        try {
            block()
        } catch (syncError: SyncException) {
            notify(syncError.error.messageRes())
        }
    }
}

/** Exact Arabic message for each typed sync error (spec section 18I). */
fun SyncError.messageRes(): Int = when (this) {
    SyncError.IDENTITY -> R.string.sync_err_identity
    SyncError.UNAUTHORIZED -> R.string.sync_err_unauthorized
    SyncError.INTEGRITY -> R.string.sync_err_integrity
    SyncError.UNSUPPORTED -> R.string.sync_err_unsupported
    SyncError.BUSY -> R.string.sync_err_busy
    SyncError.UNREACHABLE -> R.string.sync_unreachable
    SyncError.PAIRING_MISMATCH -> R.string.sync_err_code_mismatch
    SyncError.DIVERGED -> R.string.sync_conflict_message
    SyncError.UNSUPPORTED_DEVICE -> R.string.sync_err_unsupported_device
    SyncError.FAILED -> R.string.sync_err_failed
}
