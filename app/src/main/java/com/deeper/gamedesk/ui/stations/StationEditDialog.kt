package com.deeper.gamedesk.ui.stations

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.ui.common.AppConfirmDialog
import com.deeper.gamedesk.ui.common.AppSheet
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDTextField
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Sizes
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * Add (station == null) or edit a station, in a bottom sheet. A station with an open session
 * cannot go to maintenance or be archived. Problems are shown on the field they belong to, once the
 * person tries to save; [errorMessage] is a reason the save was refused, shown at the top.
 * [initialType] preselects the console type of a new station (the type whose list it was added from).
 */
@Composable
fun StationEditDialog(
    station: Station?,
    suggestedNumber: Int,
    defaultHourlyRate: Money? = null,
    onSave: (StationDraft) -> Unit,
    onArchive: (() -> Unit)?,
    onDismiss: () -> Unit,
    symbol: String = "",
    errorMessage: String? = null,
    initialType: StationType? = null,
) {
    var numberText by remember { mutableStateOf((station?.number ?: suggestedNumber).toString()) }
    var name by remember { mutableStateOf(station?.name ?: "") }
    var type by remember { mutableStateOf(station?.type ?: initialType ?: StationType.PS4) }
    var rateText by remember {
        mutableStateOf(
            station?.let { Formatting.money(Money(it.hourlyRateMinor)).replace(",", "") }
                ?: defaultHourlyRate?.let { Formatting.money(it).replace(",", "") }
                ?: "",
        )
    }
    var rounding by remember { mutableStateOf<RoundingPolicy?>(station?.roundingPolicy) }
    var minimumText by remember {
        mutableStateOf(station?.minimumChargeMinor?.let { Formatting.money(Money(it)).replace(",", "") } ?: "")
    }
    var maintenance by remember { mutableStateOf(station?.status == StationStatus.MAINTENANCE) }
    var showErrors by remember { mutableStateOf(false) }
    var confirmArchive by remember { mutableStateOf(false) }

    val tokens = GameDeskTokens.colors
    val number = numberText.trim().toIntOrNull()
    // Whole pounds only: prices never carry piasters.
    val rate = Money.parseWholeMajor(rateText)
    val minimum = if (minimumText.isBlank()) null else Money.parseWholeMajor(minimumText)
    val errors = validateStationForm(numberText, name, rateText, minimumText)
    val busy = station?.activeSessionId != null
    val currency = symbol.ifBlank { null }

    AppSheet(
        title = stringResource(if (station == null) R.string.dialog_station_add else R.string.dialog_station_edit),
        onDismiss = onDismiss,
        primaryLabel = stringResource(R.string.action_save),
        onPrimary = {
            if (errors.any || number == null || rate == null) {
                showErrors = true
            } else {
                onSave(
                    StationDraft(
                        number = number,
                        name = name,
                        type = type,
                        hourlyRateMinor = rate.minor,
                        roundingPolicy = rounding,
                        minimumChargeMinor = minimum?.minor,
                        status = if (maintenance) StationStatus.MAINTENANCE else StationStatus.AVAILABLE,
                    ),
                )
            }
        },
    ) {
        if (errorMessage != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(tokens.danger.copy(alpha = 0.10f))
                    .padding(Spacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = tokens.danger,
                    modifier = Modifier.size(Sizes.iconMd),
                )
                Text(text = errorMessage, style = MaterialTheme.typography.bodyMedium, color = tokens.danger)
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            GDTextField(
                value = numberText,
                onValueChange = { numberText = it },
                label = stringResource(R.string.field_station_number),
                modifier = Modifier.weight(1f),
                error = if (showErrors && errors.number) stringResource(R.string.stations_err_number) else null,
                keyboardType = KeyboardType.Number,
            )
            GDTextField(
                value = name,
                onValueChange = { name = it },
                label = stringResource(R.string.field_station_name),
                modifier = Modifier.weight(2f),
                error = if (showErrors && errors.name) stringResource(R.string.stations_err_name) else null,
            )
        }
        FieldLabel(stringResource(R.string.field_station_type))
        ChoiceRow(
            options = StationType.entries,
            selected = type,
            label = { it.label() },
            onSelect = { type = it },
        )
        GDTextField(
            value = rateText,
            onValueChange = { rateText = it },
            label = stringResource(R.string.field_hourly_rate),
            error = if (showErrors && errors.rate) stringResource(R.string.stations_err_rate) else null,
            keyboardType = KeyboardType.Number,
            suffix = currency,
        )
        FieldLabel(stringResource(R.string.field_rounding))
        ChoiceRow(
            options = listOf<RoundingPolicy?>(null) + RoundingPolicy.entries,
            selected = rounding,
            label = { it.label() },
            onSelect = { rounding = it },
        )
        GDTextField(
            value = minimumText,
            onValueChange = { minimumText = it },
            label = stringResource(R.string.field_min_charge),
            helper = stringResource(R.string.stations_min_charge_help),
            error = if (showErrors && errors.minimumCharge) stringResource(R.string.stations_err_min) else null,
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Done,
            suffix = currency,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = Sizes.minTouchTarget)
                .toggleable(
                    value = maintenance,
                    enabled = !busy,
                    role = Role.Switch,
                    onValueChange = { maintenance = it },
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.field_maintenance),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.stations_maintenance_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = maintenance, onCheckedChange = null, enabled = !busy)
        }
        if (busy) {
            Text(
                text = stringResource(R.string.station_has_open_session),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.warning,
            )
        }
        if (onArchive != null) {
            HorizontalDivider(color = tokens.cardBorder)
            TextButton(
                onClick = { confirmArchive = true },
                enabled = !busy,
                modifier = Modifier.heightIn(min = Sizes.minTouchTarget),
            ) {
                Text(
                    text = stringResource(R.string.action_archive_station),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (busy) MaterialTheme.colorScheme.onSurfaceVariant else tokens.danger,
                )
            }
            Text(
                text = stringResource(R.string.stations_archive_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (confirmArchive && onArchive != null) {
        AppConfirmDialog(
            title = stringResource(R.string.stations_archive_title),
            message = stringResource(R.string.stations_archive_message, station?.name ?: ""),
            confirmLabel = stringResource(R.string.stations_archive_confirm),
            onConfirm = {
                confirmArchive = false
                onArchive()
            },
            onDismiss = { confirmArchive = false },
            destructive = true,
        )
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
