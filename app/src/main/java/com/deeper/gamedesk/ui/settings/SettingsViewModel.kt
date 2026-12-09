package com.deeper.gamedesk.ui.settings

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.AuditEvent
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.enabledMethods
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.ui.common.ActionViewModel
import java.io.IOException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** At most this many characters are read from a picked backup file (about 20 MB of text). */
private const val MAX_BACKUP_CHARS = 20_000_000

private const val AUDIT_VIEWER_LIMIT = 200

data class SettingsUiState(
    val settings: ShopSettings = ShopSettings(),
    val audit: List<AuditEvent> = emptyList(),
)

class SettingsViewModel(private val container: AppContainer) : ActionViewModel() {

    val state: StateFlow<SettingsUiState> = combine(
        container.settings.observe(),
        container.database.auditDao().observeRecent(AUDIT_VIEWER_LIMIT),
    ) { settings, audit ->
        SettingsUiState(settings, audit)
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
        container.settings.save(
            current.copy(
                shopName = shopName.trim(),
                currencySymbol = currencySymbol.trim(),
                defaultHourlyRateMinor = defaultHourlyRate?.minor,
                minimumChargeMinor = minimumCharge.minor,
                roundingPolicy = rounding,
            ),
        )
        notify(R.string.msg_settings_saved)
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
        container.settings.save(state.value.settings.copy(darkTheme = enabled))
    }

    fun setLogo(uri: String) = guarded {
        container.settings.save(state.value.settings.copy(logoUri = uri))
    }

    fun clearLogo() = guarded {
        container.settings.save(state.value.settings.copy(logoUri = null))
    }

    // ---- PIN -------------------------------------------------------------------------------

    fun setPin(pin: String, confirm: String) = guarded {
        if (pin != confirm) {
            notify(R.string.err_pin_mismatch)
            return@guarded
        }
        when (val outcome = container.settings.setPin(pin)) {
            is Outcome.Ok -> notify(R.string.msg_pin_saved)
            is Outcome.Fail -> handle(outcome)
        }
    }

    fun changePin(currentPin: String, pin: String, confirm: String) = guarded {
        if (!container.settings.verifyPin(currentPin)) {
            notify(R.string.err_wrong_pin)
            return@guarded
        }
        if (pin != confirm) {
            notify(R.string.err_pin_mismatch)
            return@guarded
        }
        when (val outcome = container.settings.setPin(pin)) {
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

    /** Used by the lock screen; [onResult] gets true when the PIN matched. */
    fun unlock(pin: String, onResult: (Boolean) -> Unit) = guarded {
        onResult(container.settings.verifyPin(pin))
    }

    // ---- Backup ----------------------------------------------------------------------------

    /** Writes the full backup to the document the user picked. */
    fun exportBackup(target: Uri) = guarded {
        try {
            val json = container.backup.exportJson()
            val written = container.appContext.contentResolver.openOutputStream(target, "wt")?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
                true
            } ?: false
            notify(if (written) R.string.msg_backup_exported else R.string.err_backup_write_failed)
        } catch (io: IOException) {
            notify(R.string.err_backup_write_failed)
        }
    }

    /** Restores the document the user picked, after the screen already warned about replacement. */
    fun importBackup(source: Uri) = guarded {
        val text = try {
            container.appContext.contentResolver.openInputStream(source)?.use { input ->
                String(input.readBytes().take(MAX_BACKUP_CHARS).toByteArray(), Charsets.UTF_8)
            }
        } catch (io: IOException) {
            null
        }
        if (text == null) {
            notify(R.string.err_invalid_backup)
            return@guarded
        }
        when (val outcome = container.backup.importJson(text)) {
            is Outcome.Ok -> notify(R.string.msg_backup_restored)
            is Outcome.Fail -> handle(outcome)
        }
    }
}
