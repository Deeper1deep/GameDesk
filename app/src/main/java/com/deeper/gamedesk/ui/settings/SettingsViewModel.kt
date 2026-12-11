package com.deeper.gamedesk.ui.settings

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.auth.AuthState
import com.deeper.gamedesk.data.auth.PinLockout
import com.deeper.gamedesk.data.backup.BackupImportSource
import com.deeper.gamedesk.data.db.AuditEvent
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.enabledMethods
import com.deeper.gamedesk.data.repo.FailReason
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

    // The export password is held only across the file-picker step of one
    // encrypted export, then cleared — on completion, failure, or picker
    // cancellation. It is never persisted or kept in UI state.
    private var pendingExportPassword: CharArray? = null

    /** Validated password from the dialog, waiting for the picked destination. */
    fun prepareEncryptedExport(password: String) {
        clearPendingExportPassword()
        pendingExportPassword = password.toCharArray()
    }

    /** Picker cancelled or dialog dismissed: forget the password. */
    fun cancelEncryptedExport() = clearPendingExportPassword()

    private fun clearPendingExportPassword() {
        pendingExportPassword?.let { it.fill('\u0000') }
        pendingExportPassword = null
    }

    /** Writes the password-protected backup to the document the user picked. */
    fun exportEncryptedBackup(target: Uri) = guarded {
        val password = pendingExportPassword
        pendingExportPassword = null
        if (password == null) {
            notify(R.string.err_backup_export_failed)
            return@guarded
        }
        try {
            val outcome = container.appContext.contentResolver.openOutputStream(target, "wt")?.use { out ->
                container.backup.exportEncryptedTo(out, password)
            }
            when (outcome) {
                is Outcome.Ok -> notify(R.string.msg_backup_exported)
                is Outcome.Fail -> handle(outcome)
                null -> notify(R.string.err_backup_export_failed)
            }
        } catch (io: IOException) {
            notify(R.string.err_backup_export_failed)
        } finally {
            password.fill('\u0000')
        }
    }

    /** Ends the staff session; the gate returns to the sign-in screen. */
    fun logout() = guarded {
        handle(container.authentication.signOut())
    }

    /** Which restore dialog the screen should show for the picked file. */
    enum class ImportPrompt { CONFIRM_PLAIN, ENTER_PASSWORD }

    private val _importPrompt = MutableStateFlow<ImportPrompt?>(null)
    val importPrompt: StateFlow<ImportPrompt?> = _importPrompt.asStateFlow()

    /** Error shown inside the restore-password dialog (wrong password: retry in place). */
    private val _restorePasswordError = MutableStateFlow<Int?>(null)
    val restorePasswordError: StateFlow<Int?> = _restorePasswordError.asStateFlow()

    // The picked file's bytes, held only while its restore dialog is open.
    private var pendingImportBytes: ByteArray? = null

    private fun clearPendingImport() {
        pendingImportBytes?.let { it.fill(0) }
        pendingImportBytes = null
        _importPrompt.value = null
        _restorePasswordError.value = null
    }

    /**
     * Reads the picked file and identifies it: plain JSON goes to the usual
     * replacement confirmation, an encrypted envelope asks for its password,
     * and corrupt or unsupported files are refused with their exact error.
     * Nothing is restored here.
     */
    fun inspectImport(source: Uri) = guarded {
        clearPendingImport()
        val inspected = try {
            container.appContext.contentResolver.openInputStream(source)?.use { input ->
                container.backup.inspectImport(input)
            }
        } catch (io: IOException) {
            null
        }
        when (inspected) {
            is BackupImportSource.Plain -> {
                pendingImportBytes = inspected.bytes
                _importPrompt.value = ImportPrompt.CONFIRM_PLAIN
            }
            is BackupImportSource.Encrypted -> {
                pendingImportBytes = inspected.bytes
                _importPrompt.value = ImportPrompt.ENTER_PASSWORD
            }
            is BackupImportSource.Failed -> handle(Outcome.Fail(inspected.reason))
            null -> notify(R.string.err_backup_import_failed)
        }
    }

    /** Confirmed plain restore: the existing validation and replacement pipeline. */
    fun confirmPlainImport() = guarded {
        val bytes = pendingImportBytes
        clearPendingImport()
        if (bytes == null) {
            notify(R.string.err_backup_import_failed)
            return@guarded
        }
        when (val outcome = container.backup.importPlain(bytes)) {
            is Outcome.Ok -> notify(R.string.msg_backup_restored)
            is Outcome.Fail -> handle(outcome)
        }
        bytes.fill(0)
    }

    /**
     * Encrypted restore attempt. A wrong password keeps the dialog open with
     * the exact authentication error so the owner can retry; any other
     * outcome closes it. The password copy is cleared either way.
     */
    fun submitRestorePassword(password: String) = guarded {
        val bytes = pendingImportBytes
        if (bytes == null) {
            clearPendingImport()
            notify(R.string.err_backup_import_failed)
            return@guarded
        }
        if (password.isEmpty()) {
            _restorePasswordError.value = R.string.backup_password_empty
            return@guarded
        }
        val chars = password.toCharArray()
        val outcome = try {
            container.backup.importEncrypted(bytes, chars)
        } finally {
            chars.fill('\u0000')
        }
        when (outcome) {
            is Outcome.Ok -> {
                clearPendingImport()
                notify(R.string.msg_backup_restored)
            }
            is Outcome.Fail -> {
                if (outcome.reason == FailReason.BACKUP_WRONG_PASSWORD ||
                    outcome.reason == FailReason.BACKUP_PASSWORD_EMPTY
                ) {
                    _restorePasswordError.value = R.string.err_backup_wrong_password
                } else {
                    clearPendingImport()
                    handle(outcome)
                }
            }
        }
    }

    /** Restore dialog dismissed: forget the picked file and any error. */
    fun cancelImport() = clearPendingImport()

    override fun onCleared() {
        clearPendingExportPassword()
        clearPendingImport()
        super.onCleared()
    }
}
