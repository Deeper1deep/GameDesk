package com.deeper.gamedesk.ui.settings

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.Sync
import com.deeper.gamedesk.ui.common.AppSheet
import com.deeper.gamedesk.ui.common.AppConfirmDialog
import com.deeper.gamedesk.ui.common.PageColumn
import com.deeper.gamedesk.ui.common.BackHeader
import com.deeper.gamedesk.ui.common.Group
import com.deeper.gamedesk.ui.common.NavRow
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthenticationMode
import com.deeper.gamedesk.data.backup.EncryptedBackup
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.enabledMethods
import com.deeper.gamedesk.ui.common.AppScreenHeader
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.GameDeskLockup
import com.deeper.gamedesk.ui.common.ShopLogoImage
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.common.auditLabel
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.staff.CurrentUserCard
import com.deeper.gamedesk.ui.sync.SyncSettingsSection
import com.deeper.gamedesk.ui.staff.StaffActivationScreen
import com.deeper.gamedesk.ui.staff.StaffManageScreen
import com.deeper.gamedesk.ui.staff.StaffManageUiState
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing
import com.deeper.gamedesk.ui.theme.ThemeMode
import com.deeper.gamedesk.ui.theme.ThemePreference
import com.deeper.gamedesk.update.ApkDownloader
import com.deeper.gamedesk.update.ApkVerifier
import com.deeper.gamedesk.update.PackageApkInspector
import com.deeper.gamedesk.update.DownloadFailure
import com.deeper.gamedesk.update.DownloadResult
import com.deeper.gamedesk.update.FailureReason
import com.deeper.gamedesk.update.HttpFetcher
import com.deeper.gamedesk.update.UpdateChecker
import com.deeper.gamedesk.update.UpdateEvent
import com.deeper.gamedesk.update.UpdateInfo
import com.deeper.gamedesk.update.UpdateInstaller
import com.deeper.gamedesk.update.UpdateUiState
import com.deeper.gamedesk.update.reduce
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import com.deeper.gamedesk.ui.common.PanelDivider
import com.deeper.gamedesk.ui.common.SegmentedControl
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(viewModel: SettingsViewModel = appViewModel { SettingsViewModel(it) }) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(SettingsPage.MAIN) }
    BackHandler(enabled = page != SettingsPage.MAIN) { page = SettingsPage.MAIN }
    when (page) {
        SettingsPage.ACTIVATE -> {
            StaffActivationScreen(
                pinSet = state.settings.pinHash != null,
                onDone = { page = SettingsPage.MAIN },
            )
            return
        }
        SettingsPage.STAFF -> {
            StaffManageScreen(onBack = { page = SettingsPage.MAIN })
            return
        }
        else -> Unit
    }
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }

    // Editable copies of the stored values. They are refilled every time a form page is opened,
    // so leaving a page without saving drops what was typed there instead of saving it later
    // from another page.
    var initialized by rememberSaveable { mutableStateOf(false) }
    var shopName by rememberSaveable { mutableStateOf("") }
    var symbol by rememberSaveable { mutableStateOf("") }
    var defaultRateText by rememberSaveable { mutableStateOf("") }
    var minimumText by rememberSaveable { mutableStateOf("") }
    var rounding by rememberSaveable { mutableStateOf(RoundingPolicy.PER_MINUTE_NEAREST) }
    fun loadFields() {
        val s = state.settings
        shopName = s.shopName
        symbol = s.currencySymbol
        defaultRateText = s.defaultHourlyRateMinor?.let { Formatting.money(Money(it)).replace(",", "") } ?: ""
        minimumText = if (s.minimumChargeMinor > 0) Formatting.money(Money(s.minimumChargeMinor)).replace(",", "") else ""
        rounding = s.roundingPolicy
    }
    LaunchedEffect(state.settings) {
        if (!initialized) {
            loadFields()
            initialized = true
        }
    }

    var exportChoice by remember { mutableStateOf(false) }
    var exportPasswordDialog by remember { mutableStateOf(false) }
    var pinDialog by remember { mutableStateOf<PinDialogKind?>(null) }
    val importPrompt by viewModel.importPrompt.collectAsStateWithLifecycle()
    val restorePasswordError by viewModel.restorePasswordError.collectAsStateWithLifecycle()

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri -> uri?.let(viewModel::exportBackup) }
    val encryptedExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null) viewModel.cancelEncryptedExport() else viewModel.exportEncryptedBackup(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let(viewModel::inspectImport) }
    val logoLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri?.let {
            try {
                context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (denied: SecurityException) {
                // Some providers do not offer persistable grants; the URI still works this session.
            }
            viewModel.setLogo(it.toString())
        }
    }

    val defaultRate = if (defaultRateText.isBlank()) Money.ZERO else Money.parseWholeMajor(defaultRateText)
    val minimum = if (minimumText.isBlank()) Money.ZERO else Money.parseWholeMajor(minimumText)
    val moneyValid = defaultRate != null && minimum != null
    val save = {
        viewModel.saveBasics(
            shopName,
            symbol,
            defaultRate?.takeIf { defaultRateText.isNotBlank() },
            minimum ?: Money.ZERO,
            rounding,
        )
    }
    val back = { page = SettingsPage.MAIN }

    PageColumn(snackbar = snackbar) {
        item(key = "header-$page") {
            if (page == SettingsPage.MAIN) {
                AppScreenHeader(title = stringResource(R.string.nav_settings))
            } else {
                BackHeader(title = stringResource(page.title), onBack = back)
            }
        }
        when (page) {
            SettingsPage.MAIN -> {
                item(key = "shop") {
                    Group(stringResource(R.string.settings_section_shop), contentPadding = 0.dp, spacing = 0.dp) {
                        Box(modifier = Modifier.padding(Spacing.md)) { ShopSummary(state.settings) }
                        PanelDivider(inset = 0.dp)
                        NavRow(
                            icon = Icons.Rounded.Storefront,
                            title = stringResource(R.string.settings_hub_shop),
                            supporting = stringResource(R.string.settings_hub_shop_note),
                            onClick = { loadFields(); page = SettingsPage.SHOP },
                            tint = GameDeskTokens.colors.accentText,
                        )
                        PanelDivider(inset = 64.dp)
                        NavRow(
                            icon = Icons.Rounded.Payments,
                            title = stringResource(R.string.settings_hub_billing),
                            supporting = stringResource(R.string.settings_hub_billing_note),
                            onClick = { loadFields(); page = SettingsPage.BILLING },
                            tint = GameDeskTokens.colors.success,
                        )
                    }
                }
                item(key = "appearance") {
                    var themeMode by remember { mutableStateOf(ThemePreference.mode.value) }
                    AppearanceCard(
                        mode = themeMode,
                        onMode = { picked ->
                            themeMode = picked
                            ThemePreference.set(context, picked)
                        },
                    )
                }
                item(key = "team") {
                    Group(stringResource(R.string.settings_hub_team), contentPadding = 0.dp, spacing = 0.dp) {
                        NavRow(
                            icon = Icons.Rounded.Badge,
                            title = stringResource(R.string.settings_hub_accounts),
                            supporting = state.auth.staffName
                                ?: stringResource(R.string.settings_hub_accounts_note),
                            onClick = { page = SettingsPage.TEAM },
                            tint = GameDeskTokens.colors.info,
                        )
                        PanelDivider(inset = 64.dp)
                        NavRow(
                            icon = Icons.Rounded.History,
                            title = stringResource(R.string.settings_section_audit),
                            supporting = stringResource(R.string.settings_hub_audit_note),
                            onClick = { page = SettingsPage.AUDIT },
                            tint = GameDeskTokens.colors.warning,
                        )
                    }
                }
                val canBackup = state.auth.can(AppPermission.BACKUP_EXPORT) ||
                    state.auth.can(AppPermission.BACKUP_IMPORT)
                // Sync configuration is owner territory, like PIN management.
                val canSync = state.auth.can(AppPermission.MANAGE_STAFF)
                if (canBackup || canSync) {
                    item(key = "data") {
                        Group(stringResource(R.string.settings_hub_data), contentPadding = 0.dp, spacing = 0.dp) {
                            if (canBackup) {
                                NavRow(
                                    icon = Icons.Rounded.Backup,
                                    title = stringResource(R.string.settings_section_backup),
                                    supporting = stringResource(R.string.settings_hub_backup_note),
                                    onClick = { page = SettingsPage.BACKUP },
                                    tint = MaterialTheme.colorScheme.secondary,
                                )
                            }
                            if (canBackup && canSync) PanelDivider(inset = 64.dp)
                            if (canSync) {
                                NavRow(
                                    icon = Icons.Rounded.Sync,
                                    title = stringResource(R.string.sync_title),
                                    supporting = stringResource(R.string.settings_hub_sync_note),
                                    onClick = { page = SettingsPage.SYNC },
                                    tint = GameDeskTokens.colors.info,
                                )
                            }
                        }
                    }
                }
                item(key = "update") { UpdateCard() }
                item(key = "about") { AboutCard() }
            }

            SettingsPage.SHOP -> item(key = "shop-form") {
                ShopCard(
                    settings = state.settings,
                    shopName = shopName,
                    onShopName = { shopName = it },
                    symbol = symbol,
                    onSymbol = { symbol = it },
                    onChooseLogo = { logoLauncher.launch(arrayOf("image/*")) },
                    onRemoveLogo = viewModel::clearLogo,
                    saveEnabled = moneyValid,
                    onSave = save,
                )
            }

            SettingsPage.BILLING -> {
                item(key = "billing-form") {
                    BillingCard(
                        defaultRateText = defaultRateText,
                        onDefaultRate = { defaultRateText = it },
                        minimumText = minimumText,
                        onMinimum = { minimumText = it },
                        rounding = rounding,
                        onRounding = { rounding = it },
                        moneyValid = moneyValid,
                        onSave = save,
                    )
                }
                item(key = "methods") {
                    PaymentMethodsCard(settings = state.settings, onToggle = viewModel::toggleMethod)
                }
            }

            SettingsPage.TEAM -> {
                item(key = "staff") {
                    StaffCard(
                        state = state,
                        onActivate = { page = SettingsPage.ACTIVATE },
                        onManage = { page = SettingsPage.STAFF },
                        onLogout = viewModel::logout,
                    )
                }
                // PIN management is owner territory in staff mode (the PIN is the
                // recovery route); legacy mode keeps it exactly as before.
                if (state.auth.can(AppPermission.MANAGE_STAFF)) {
                    item(key = "pin") {
                        SecurityCard(
                            pinSet = state.settings.pinHash != null,
                            staffMode = state.auth.mode == AuthenticationMode.STAFF_ACCOUNTS,
                            onAction = { pinDialog = it },
                        )
                    }
                }
            }

            SettingsPage.AUDIT -> item(key = "audit") { AuditCard(state = state) }

            SettingsPage.BACKUP -> item(key = "backup") {
                BackupCard(
                    canExport = state.auth.can(AppPermission.BACKUP_EXPORT),
                    canImport = state.auth.can(AppPermission.BACKUP_IMPORT),
                    onExport = { exportChoice = true },
                    onImport = { importLauncher.launch(arrayOf("application/json", "text/*", "application/octet-stream")) },
                )
            }

            SettingsPage.SYNC -> {
                if (state.auth.can(AppPermission.MANAGE_STAFF)) item(key = "sync") { SyncSettingsSection() }
            }

            SettingsPage.ACTIVATE, SettingsPage.STAFF -> Unit
        }
    }

    if (exportChoice) {
        AppSheet(
            title = stringResource(R.string.settings_backup_export),
            onDismiss = { exportChoice = false },
            primaryLabel = stringResource(R.string.backup_export_protected),
            onPrimary = {
                exportChoice = false
                exportPasswordDialog = true
            },
            secondaryLabel = null,
        ) {
            GDButton(
                text = stringResource(R.string.backup_export_plain),
                onClick = {
                    exportChoice = false
                    exportLauncher.launch("gamedesk-backup-${LocalDate.now()}.json")
                },
                style = GDButtonStyle.SECONDARY,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (exportPasswordDialog) {
        ExportPasswordDialog(
            onDismiss = { exportPasswordDialog = false },
            onConfirmed = { password ->
                exportPasswordDialog = false
                viewModel.prepareEncryptedExport(password)
                encryptedExportLauncher.launch("gamedesk-backup-${LocalDate.now()}.gdbk")
            },
        )
    }

    when (importPrompt) {
        SettingsViewModel.ImportPrompt.CONFIRM_PLAIN -> {
            AppConfirmDialog(
                title = stringResource(R.string.backup_confirm_title),
                message = stringResource(R.string.backup_confirm_text),
                confirmLabel = stringResource(R.string.action_import),
                onConfirm = viewModel::confirmPlainImport,
                onDismiss = viewModel::cancelImport,
                destructive = true,
            )
        }
        SettingsViewModel.ImportPrompt.ENTER_PASSWORD -> {
            RestorePasswordDialog(
                errorRes = restorePasswordError,
                onDismiss = viewModel::cancelImport,
                onRestore = viewModel::submitRestorePassword,
            )
        }
        null -> Unit
    }

    pinDialog?.let { kind ->
        PinDialog(
            kind = kind,
            onDismiss = { pinDialog = null },
            onSet = { pin, confirm -> viewModel.setPin(pin, confirm); pinDialog = null },
            onChange = { old, pin, confirm -> viewModel.changePin(old, pin, confirm); pinDialog = null },
            onRemove = { pin -> viewModel.clearPin(pin); pinDialog = null },
        )
    }
}

private enum class PinDialogKind { SET, CHANGE, REMOVE }

private enum class SettingsPage(@StringRes val title: Int) {
    MAIN(R.string.nav_settings),
    SHOP(R.string.settings_hub_shop),
    BILLING(R.string.settings_hub_billing),
    TEAM(R.string.settings_hub_accounts),
    AUDIT(R.string.settings_section_audit),
    BACKUP(R.string.settings_section_backup),
    SYNC(R.string.sync_title),
    ACTIVATE(R.string.staff_activate_title),
    STAFF(R.string.staff_manage_title),
}

/** The shop at a glance: its own logo (kept exactly as the owner chose it) and name. */
@Composable
private fun ShopSummary(settings: ShopSettings) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        modifier = Modifier.fillMaxWidth(),
    ) {
        ShopLogoImage(uriString = settings.logoUri, modifier = Modifier.size(64.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = settings.shopName.ifBlank { stringResource(R.string.settings_hub_unnamed) },
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = stringResource(
                    R.string.settings_hub_currency,
                    settings.currencySymbol.ifBlank { stringResource(R.string.default_currency_symbol) },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun ShopCard(
    settings: ShopSettings,
    shopName: String,
    onShopName: (String) -> Unit,
    symbol: String,
    onSymbol: (String) -> Unit,
    onChooseLogo: () -> Unit,
    onRemoveLogo: () -> Unit,
    saveEnabled: Boolean,
    onSave: () -> Unit,
) {
    GDCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            OutlinedTextField(
                value = shopName,
                onValueChange = onShopName,
                label = { Text(stringResource(R.string.settings_shop_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = symbol,
                onValueChange = onSymbol,
                label = { Text(stringResource(R.string.settings_currency)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                ShopLogoImage(uriString = settings.logoUri, modifier = Modifier.size(72.dp))
                Text(
                    text = stringResource(
                        if (settings.logoUri != null) R.string.settings_logo_set else R.string.settings_logo_none,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                GDButton(
                    text = stringResource(R.string.settings_logo_choose),
                    onClick = onChooseLogo,
                    style = GDButtonStyle.OUTLINE,
                    compact = true,
                )
                if (settings.logoUri != null) {
                    GDButton(
                        text = stringResource(R.string.settings_logo_remove),
                        onClick = onRemoveLogo,
                        style = GDButtonStyle.TEXT,
                        compact = true,
                    )
                }
            }
            GDButton(
                text = stringResource(R.string.action_save),
                onClick = onSave,
                enabled = saveEnabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun BillingCard(
    defaultRateText: String,
    onDefaultRate: (String) -> Unit,
    minimumText: String,
    onMinimum: (String) -> Unit,
    rounding: RoundingPolicy,
    onRounding: (RoundingPolicy) -> Unit,
    moneyValid: Boolean,
    onSave: () -> Unit,
) {
    GDCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SectionTitle(stringResource(R.string.settings_section_billing))
            OutlinedTextField(
                value = defaultRateText,
                onValueChange = onDefaultRate,
                label = { Text(stringResource(R.string.settings_default_rate)) },
                isError = !moneyValid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = minimumText,
                onValueChange = onMinimum,
                label = { Text(stringResource(R.string.settings_minimum_charge)) },
                isError = !moneyValid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.settings_rounding),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ChoiceRow(
                options = RoundingPolicy.entries,
                selected = rounding,
                label = { it.label() },
                onSelect = onRounding,
            )
            GDButton(
                text = stringResource(R.string.action_save),
                onClick = onSave,
                enabled = moneyValid,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaymentMethodsCard(settings: ShopSettings, onToggle: (PaymentMethod) -> Unit) {
    val enabled = settings.enabledMethods()
    GDCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SectionTitle(stringResource(R.string.settings_section_payment_methods))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                PaymentMethod.entries.forEach { method ->
                    FilterChip(
                        selected = method in enabled,
                        onClick = { onToggle(method) },
                        label = { Text(method.label()) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AppearanceCard(mode: ThemeMode, onMode: (ThemeMode) -> Unit) {
    Group(stringResource(R.string.settings_theme_mode)) {
        SegmentedControl(
            options = listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.SYSTEM),
            selected = mode,
            label = {
                stringResource(
                    when (it) {
                        ThemeMode.LIGHT -> R.string.theme_mode_light
                        ThemeMode.DARK -> R.string.theme_mode_dark
                        ThemeMode.SYSTEM -> R.string.theme_mode_system
                    },
                )
            },
            onSelect = onMode,
        )
    }
}

/**
 * Staff accounts entry point. Legacy mode: optional activation. Staff mode:
 * the current user, management (MANAGE_STAFF only) and logout.
 */
@Composable
private fun StaffCard(
    state: SettingsUiState,
    onActivate: () -> Unit,
    onManage: () -> Unit,
    onLogout: () -> Unit,
) {
    var confirmLogout by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
        if (state.auth.mode == AuthenticationMode.LEGACY_PIN) {
            GDCard(modifier = Modifier.fillMaxWidth()) {
                SectionTitle(stringResource(R.string.staff_activate_title))
                Text(
                    text = stringResource(R.string.staff_activate_optional),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                GDButton(
                    text = stringResource(R.string.staff_activate_title),
                    onClick = onActivate,
                    style = GDButtonStyle.SECONDARY,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            CurrentUserCard(state = StaffManageUiState(auth = state.auth, loaded = true))
            com.deeper.gamedesk.ui.staff.QuickAccessCard(
                isOwner = state.auth.roleType == com.deeper.gamedesk.data.auth.BuiltInRoles.OWNER_TYPE,
            )
            GDCard(modifier = Modifier.fillMaxWidth()) {
                SectionTitle(stringResource(R.string.staff_manage_title))
                if (state.auth.can(AppPermission.MANAGE_STAFF)) {
                    GDButton(
                        text = stringResource(R.string.staff_manage_title),
                        onClick = onManage,
                        style = GDButtonStyle.SECONDARY,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                GDButton(
                    text = stringResource(R.string.staff_logout),
                    onClick = { confirmLogout = true },
                    style = GDButtonStyle.DANGER,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    if (confirmLogout) {
        AppConfirmDialog(
            title = stringResource(R.string.staff_logout),
            message = stringResource(R.string.staff_logout_confirm),
            confirmLabel = stringResource(R.string.staff_logout),
            onConfirm = {
                confirmLogout = false
                onLogout()
            },
            onDismiss = { confirmLogout = false },
        )
    }
}

@Composable
private fun SecurityCard(pinSet: Boolean, staffMode: Boolean, onAction: (PinDialogKind) -> Unit) {
    GDCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SectionTitle(stringResource(R.string.settings_section_security))
            Text(
                text = stringResource(if (pinSet) R.string.settings_pin_set else R.string.settings_pin_not_set),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.settings_pin_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (pinSet) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    GDButton(
                        text = stringResource(R.string.settings_pin_change),
                        onClick = { onAction(PinDialogKind.CHANGE) },
                        style = GDButtonStyle.SECONDARY,
                    )
                    // In staff mode the PIN is the owner-recovery route and
                    // must stay set; the repository refuses removal too.
                    if (!staffMode) {
                        GDButton(
                            text = stringResource(R.string.settings_pin_remove),
                            onClick = { onAction(PinDialogKind.REMOVE) },
                            style = GDButtonStyle.DANGER,
                        )
                    }
                }
            } else {
                GDButton(
                    text = stringResource(R.string.settings_pin_set_action),
                    onClick = { onAction(PinDialogKind.SET) },
                    style = GDButtonStyle.SECONDARY,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun BackupCard(
    canExport: Boolean,
    canImport: Boolean,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    GDCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Text(
                text = stringResource(R.string.settings_backup_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (canExport) {
                GDButton(
                    text = stringResource(R.string.settings_backup_export),
                    onClick = onExport,
                    style = GDButtonStyle.SECONDARY,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (canImport) {
                GDButton(
                    text = stringResource(R.string.settings_backup_import),
                    onClick = onImport,
                    style = GDButtonStyle.DANGER,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun UpdateCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val installed = remember(context) { installedVersion(context) }
    val downloader = remember(context) { ApkDownloader { context.cacheDir } }
    var state by remember(context) { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }

    fun check() {
        state = reduce(state, UpdateEvent.CheckStarted)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                UpdateChecker(HttpFetcher::get).check(installed.versionCode)
            }
            state = reduce(state, UpdateEvent.CheckFinished(result))
        }
    }

    fun install(file: java.io.File) {
        UpdateInstaller.installIntent(context, file)?.let { intent ->
            try {
                context.startActivity(intent)
            } catch (missing: Exception) {
                // No package installer to open; the card still shows the file is ready.
            }
        }
    }

    fun download(info: UpdateInfo) {
        state = reduce(state, UpdateEvent.DownloadStarted)
        scope.launch {
            // The installer is only reachable through DownloadResult.Done, which the downloader
            // returns only after the size, SHA-256, package and signing-key checks have passed.
            val verifier = PackageApkInspector.trustedApp(context)?.let {
                ApkVerifier(PackageApkInspector(context), it)
            }
            val result = downloader.download(
                url = info.apkUrl,
                fileName = "GameDesk-${info.versionName}.apk",
                expectedSizeBytes = info.sizeBytes,
                // No readable identity for this app means nothing can be trusted: refuse.
                verify = { file ->
                    if (verifier == null) DownloadFailure.UNTRUSTED else verifier.verify(file, info)
                },
            ) { percent ->
                state = reduce(state, UpdateEvent.DownloadProgress(percent))
            }
            when (result) {
                is DownloadResult.Done -> {
                    state = reduce(state, UpdateEvent.DownloadFinished(result.file.absolutePath))
                    install(result.file)
                }
                is DownloadResult.Failed -> state = reduce(state, UpdateEvent.DownloadFailed(result.reason))
            }
        }
    }

    // The automatic check on opening the screen; the button repeats it on demand.
    LaunchedEffect(context) { check() }

    GDCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SectionTitle(stringResource(R.string.settings_section_update))
            Text(
                text = stringResource(R.string.settings_version_current, installed.versionName),
                style = MaterialTheme.typography.bodyMedium,
            )
            when (val current = state) {
                UpdateUiState.Idle, UpdateUiState.Checking -> Text(
                    text = stringResource(R.string.settings_update_checking),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                UpdateUiState.UpToDate -> {
                    Text(
                        text = stringResource(R.string.settings_update_up_to_date),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    GDButton(
                        text = stringResource(R.string.settings_update_check),
                        onClick = { check() },
                        style = GDButtonStyle.SECONDARY,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is UpdateUiState.Available -> {
                    Text(
                        text = stringResource(R.string.settings_update_available, current.info.versionName),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    GDButton(
                        text = stringResource(R.string.settings_update_open),
                        onClick = { download(current.info) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    GDButton(
                        text = stringResource(R.string.settings_update_check),
                        onClick = { check() },
                        style = GDButtonStyle.SECONDARY,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is UpdateUiState.Downloading -> {
                    Text(
                        text = stringResource(R.string.settings_update_downloading, current.percent),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(R.string.settings_update_available, current.info.versionName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                is UpdateUiState.Ready -> {
                    Text(
                        text = stringResource(R.string.settings_update_ready, current.info.versionName),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    GDButton(
                        text = stringResource(R.string.settings_update_install),
                        onClick = { install(java.io.File(current.apkPath)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is UpdateUiState.Failed -> {
                    Text(
                        text = stringResource(failureText(current.reason)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    GDButton(
                        text = stringResource(R.string.settings_update_check),
                        onClick = { check() },
                        style = GDButtonStyle.SECONDARY,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is UpdateUiState.DownloadFailed -> {
                    Text(
                        text = stringResource(downloadFailureText(current.reason)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    GDButton(
                        text = stringResource(R.string.settings_update_check),
                        onClick = { check() },
                        style = GDButtonStyle.SECONDARY,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private fun failureText(reason: FailureReason): Int = when (reason) {
    FailureReason.NETWORK, FailureReason.TIMEOUT -> R.string.settings_update_offline
    else -> R.string.settings_update_failed
}

private fun downloadFailureText(reason: DownloadFailure): Int = when (reason) {
    DownloadFailure.NETWORK, DownloadFailure.TIMEOUT -> R.string.settings_update_offline
    DownloadFailure.STORAGE -> R.string.settings_update_no_space
    DownloadFailure.HTTP -> R.string.settings_update_failed
    DownloadFailure.INCOMPLETE -> R.string.settings_update_incomplete
    DownloadFailure.CORRUPT -> R.string.settings_update_corrupt
    DownloadFailure.UNTRUSTED -> R.string.settings_update_untrusted
    DownloadFailure.UNVERIFIABLE -> R.string.settings_update_unverifiable
}

/** The installed build's version, read from PackageManager (this app has no BuildConfig fields). */
private data class InstalledVersion(val versionName: String, val versionCode: Int)

private fun installedVersion(context: Context): InstalledVersion = try {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        info.longVersionCode.toInt()
    } else {
        info.versionCode
    }
    InstalledVersion(info.versionName.orEmpty(), code)
} catch (missing: Exception) {
    InstalledVersion("", 0)
}

private fun openInBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (noBrowser: Exception) {
        // A device with no browser to open it: the row still shows the newer version.
    }
}

@Composable
private fun AuditCard(state: SettingsUiState) {
    GDCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            if (state.audit.isEmpty()) {
                Text(
                    text = stringResource(R.string.audit_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                state.audit.forEachIndexed { index, event ->
                    if (index > 0) HorizontalDivider(color = GameDeskTokens.colors.cardBorder)
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        val actorName = event.actorStaffId?.let { state.staffNames[it] }
                            ?: stringResource(R.string.audit_actor_unknown)
                        Text(
                            text = event.action.auditLabel(),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "$actorName • ${Formatting.dateTime(event.atWall)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        event.detail?.let { detail ->
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PinDialog(
    kind: PinDialogKind,
    onDismiss: () -> Unit,
    onSet: (String, String) -> Unit,
    onChange: (String, String, String) -> Unit,
    onRemove: (String) -> Unit,
) {
    var current by rememberSaveable { mutableStateOf("") }
    var pin by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    val ready = when (kind) {
        PinDialogKind.SET -> pin.isNotBlank() && confirm.isNotBlank()
        PinDialogKind.CHANGE -> current.isNotBlank() && pin.isNotBlank() && confirm.isNotBlank()
        PinDialogKind.REMOVE -> current.isNotBlank()
    }

    AppSheet(
        title = stringResource(
            when (kind) {
                PinDialogKind.SET -> R.string.settings_pin_set_action
                PinDialogKind.CHANGE -> R.string.settings_pin_change
                PinDialogKind.REMOVE -> R.string.settings_pin_remove
            },
        ),
        onDismiss = onDismiss,
        primaryLabel = stringResource(R.string.action_save),
        primaryEnabled = ready,
        destructive = kind == PinDialogKind.REMOVE,
        onPrimary = {
            when (kind) {
                PinDialogKind.SET -> onSet(pin, confirm)
                PinDialogKind.CHANGE -> onChange(current, pin, confirm)
                PinDialogKind.REMOVE -> onRemove(current)
            }
        },
    ) {
        if (kind != PinDialogKind.SET) {
            PinField(current, { current = it }, R.string.settings_pin_current)
        }
        if (kind != PinDialogKind.REMOVE) {
            PinField(pin, { pin = it }, R.string.settings_pin_new)
            PinField(confirm, { confirm = it }, R.string.settings_pin_confirm)
        }
    }
}

@Composable
private fun PinField(value: String, onChange: (String) -> Unit, label: Int) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) onChange(it) },
        label = { Text(stringResource(label)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth(),
    )
}


/**
 * Password entry for a protected export. Passwords live only in this
 * dialog's composition state (never saved state), are validated before the
 * file picker launches, and are cleared when the dialog closes.
 */
@Composable
private fun ExportPasswordDialog(
    onDismiss: () -> Unit,
    onConfirmed: (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var errorRes by remember { mutableStateOf<Int?>(null) }

    fun close() {
        password = ""
        confirmation = ""
        errorRes = null
        onDismiss()
    }

    AppSheet(
        title = stringResource(R.string.backup_export_protected),
        onDismiss = ::close,
        primaryLabel = stringResource(R.string.settings_backup_export),
        onPrimary = {
            when (EncryptedBackup.validateNewPassword(password, confirmation)) {
                EncryptedBackup.PasswordProblem.EMPTY -> errorRes = R.string.backup_password_empty
                EncryptedBackup.PasswordProblem.MISMATCH -> errorRes = R.string.backup_password_mismatch
                null -> {
                    val confirmed = password
                    password = ""
                    confirmation = ""
                    onConfirmed(confirmed)
                }
            }
        },
    ) {
        BackupPasswordField(
            value = password,
            onChange = { password = it; errorRes = null },
            labelRes = R.string.backup_password_label,
        )
        BackupPasswordField(
            value = confirmation,
            onChange = { confirmation = it; errorRes = null },
            labelRes = R.string.backup_password_confirm_label,
        )
        errorRes?.let { res ->
            Text(
                text = stringResource(res),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Text(
            text = stringResource(R.string.backup_password_forgotten_warning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.backup_encryption_limitation_warning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Password entry for restoring an encrypted backup. A wrong password keeps
 * this dialog open with the authentication error; the field is cleared on
 * every attempt and when the dialog closes.
 */
@Composable
private fun RestorePasswordDialog(
    errorRes: Int?,
    onDismiss: () -> Unit,
    onRestore: (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }

    fun close() {
        password = ""
        onDismiss()
    }

    AppSheet(
        title = stringResource(R.string.backup_confirm_title),
        onDismiss = ::close,
        primaryLabel = stringResource(R.string.backup_restore_action),
        onPrimary = {
            val entered = password
            password = ""
            onRestore(entered)
        },
    ) {
        Text(
            text = stringResource(R.string.backup_confirm_text),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        BackupPasswordField(
            value = password,
            onChange = { password = it },
            labelRes = R.string.backup_restore_password_label,
        )
        errorRes?.let { res ->
            Text(
                text = stringResource(res),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Obscured password field with a working visibility toggle. */
@Composable
private fun BackupPasswordField(
    value: String,
    onChange: (String) -> Unit,
    labelRes: Int,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(labelRes)) },
        singleLine = true,
        visualTransformation = if (visible) {
            VisualTransformation.None
        } else {
            PasswordVisualTransformation()
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    imageVector = if (visible) {
                        Icons.Rounded.VisibilityOff
                    } else {
                        Icons.Rounded.Visibility
                    },
                    contentDescription = stringResource(
                        if (visible) R.string.backup_password_hide else R.string.backup_password_show,
                    ),
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** About GameDesk: the brand lockup, a one-line description and the installed version. */
@Composable
private fun AboutCard() {
    val context = LocalContext.current
    val version = remember(context) { installedVersion(context) }
    GDCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SectionTitle(stringResource(R.string.settings_section_about))
            GameDeskLockup()
            Text(
                text = stringResource(R.string.about_tagline),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (version.versionName.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.about_version, version.versionName, version.versionCode),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
