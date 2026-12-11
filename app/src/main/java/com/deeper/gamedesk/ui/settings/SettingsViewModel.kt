package com.deeper.gamedesk.ui.settings

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.auth.AuthState
import com.deeper.gamedesk.data.auth.PinLockout
import com.deeper.gamedesk.data.db.AuditEvent
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.enabledMethods
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.ui.common.ActionViewModel
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

private const val AUDIT_VIEWER_LIMIT = 200

data class SettingsUiState(
    val settings: ShopSettings = ShopSettings(),
    val audit: List<AuditEvent> = emptyList(),
    val auth: AuthState = AuthState(),
    /** Staff id -> current name, for audit actor display (history survives deactivation). */
    val staffNames: Map<Long, String> = emptyMap(),
)

/** What the lock screen shows about the brute-force throttle. */
data class LockoutUi(
    val locked: Boolean = false,
    val remainingMinutes: Long = 0,
    val failedAttempts: Int = 0,
)

class SettingsViewModel(private val container: AppContainer) : ActionViewModel() {

    val state: StateFlow<SettingsUiState> = combine(
        container.settings.observe(),
        container.database.auditDao().observeRecent(AUDIT_VIEWER_LIMIT),
        container.auth.state,
        container.staff.observeAll(),
    ) { settings, audit, auth, staff ->
        SettingsUiState(
            settings = settings,
            audit = audit,
            auth = auth,
            staffNames = staff.associate { it.id to it.name },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    /** Saves the shop and billing fields. Money arrives already parsed as whole pounds. */
    fun saveBasics(
        shopName: String,
        currencySymbol: String,
        defaultHourlyRate: Money?,
        minimumCharge: Money,
        rounding: RoundingPolicy,
    ) = guarded {
        val current = state.value.settings
        when (
            val outcome = container.settings.save(
                current.copy(
                    shopName = shopName.trim(),
                    currencySymbol = currencySymbol.trim(),
                    defaultHourlyRateMinor = defaultHourlyRate?.minor,
                    minimumChargeMinor = minimumCharge.minor,
                    roundingPolicy = rounding,
                ),
            )
        ) {
            // A failed save must not claim success: the snackbar only says "saved" when
            // the settings were really written.
            is Outcome.Ok -> notify(R.string.msg_settings_saved)
            is Outcome.Fail -> handle(outcome)
        }
    }

    fun toggleMethod(method: PaymentMethod) = guarded {
        val current = state.value.settings.enabledMethods()
        val next = if (method in current) current - method else PaymentMethod.entries.filter { it in current || it == method }
        if (next.isEmpty()) {
            notify(R.string.err_need_one_method)
            return@guarded
        }
        handle(container.settings.saveEnabledMethods(next))
    }

    fun setDarkTheme(enabled: Boolean) = guarded {
        handle(container.settings.save(state.value.settings.copy(darkTheme = enabled)))
    }

    fun setLogo(uri: String) = guarded {
        handle(container.settings.save(state.value.settings.copy(logoUri = uri)))
    }

    fun clearLogo() = guarded {
        handle(container.settings.save(state.value.settings.copy(logoUri = null)))
    }

    // ---- PIN -------------------------------------------------------------------------------

    // Brute-force throttle for the lock screen. State lives in SharedPreferences, so it
    // survives process death; see PinLockout for the policy.
    // The container's instance, shared with activation and owner recovery:
    // one counter for every door that verifies the shared PIN.
    private val lockout = container.pinLockout

    private val _lockoutUi = MutableStateFlow(lockout.state().toUi())
    val lockoutUi: StateFlow<LockoutUi> = _lockoutUi.asStateFlow()

    /** Re-reads the persisted throttle (e.g. once a lockout expires) and publishes it. */
    fun refreshLockout() {
        _lockoutUi.value = lockout.state().toUi()
    }

    private fun PinLockout.State.toUi(): LockoutUi {
        val now = container.time.wallMillis()
        return LockoutUi(isLocked(now), remainingMinutes(now), failedAttempts)
    }

    /** First-time setup: no PIN exists yet, so no old PIN is required. */
    fun setPin(pin: String, confirm: String) = guarded {
        if (pin != confirm) {
            notify(R.string.err_pin_mismatch)
            return@guarded
        }
        when (val outcome = container.settings.setPin(null, pin)) {
            is Outcome.Ok -> notify(R.string.msg_pin_saved)
            is Outcome.Fail -> handle(outcome)
        }
    }

    fun changePin(currentPin: String, pin: String, confirm: String) = guarded {
        if (pin != confirm) {
            notify(R.string.err_pin_mismatch)
            return@guarded
        }
        // The old PIN is verified inside the repository; a wrong one comes back as
        // WRONG_PIN instead of silently replacing the PIN.
        when (val outcome = container.settings.setPin(currentPin, pin)) {
            is Outcome.Ok -> notify(R.string.msg_pin_saved)
            is Outcome.Fail -> handle(outcome)
        }
    }

    fun clearPin(pin: String) = guarded {
        when (val outcome = container.settings.clearPin(pin)) {
            is Outcome.Ok -> notify(R.string.msg_pin_removed)
            is Outcome.Fail -> handle(outcome)
        }
    }

    /**
     * Used by the lock screen; [onResult] gets true when the PIN matched. Wrong guesses
     * count toward the lockout, and a locked-out attempt reports false without checking
     * (or counting) anything, so guessing during a lockout buys nothing.
     */
    fun unlock(pin: String, onResult: (Boolean) -> Unit) = guarded {
        if (lockout.isLocked()) {
            _lockoutUi.value = lockout.state().toUi()
            onResult(false)
            return@guarded
        }
        if (container.settings.verifyPin(pin)) {
            _lockoutUi.value = lockout.recordSuccess().toUi()
            onResult(true)
        } else {
            _lockoutUi.value = lockout.recordFailure().toUi()
            onResult(false)
        }
    }

    // ---- Backup ----------------------------------------------------------------------------

    /** Writes the full backup to the document the user picked, streaming, not via one big string. */
    fun exportBackup(target: Uri) = guarded {
        try {
            val outcome = container.appContext.contentResolver.openOutputStream(target, "wt")?.use { out ->
                container.backup.exportTo(out)
            }
            when (outcome) {
                is Outcome.Ok -> notify(R.string.msg_backup_exported)
                is Outcome.Fail -> handle(outcome)
                null -> notify(R.string.err_backup_write_failed)
            }
        } catch (io: IOException) {
            notify(R.string.err_backup_write_failed)
        }
    }

    /** Ends the staff session; the gate returns to the sign-in screen. */
    fun logout() = guarded {
        handle(container.authentication.signOut())
    }

    /**
     * Restores the document the user picked, after the screen already warned about replacement.
     * The file is read in bounded chunks by the repository, which refuses oversize files
     * before they are ever fully loaded into memory.
     */
    fun importBackup(source: Uri) = guarded {
        val outcome = try {
            container.appContext.contentResolver.openInputStream(source)?.use { input ->
                container.backup.importStream(input)
            }
        } catch (io: IOException) {
            null
        }
        when (outcome) {
            is Outcome.Ok -> notify(R.string.msg_backup_restored)
            is Outcome.Fail -> handle(outcome)
            null -> notify(R.string.err_invalid_backup)
        }
    }
}
