package com.deeper.gamedesk.ui.stations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.StationDraft
import com.deeper.gamedesk.ui.common.ChoiceRow

import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

/** Add (station == null) or edit a station. A station with a running session cannot go to maintenance. */
@Composable
fun StationEditDialog(
    station: Station?,
    suggestedNumber: Int,
    defaultHourlyRate: Money? = null,
    onSave: (StationDraft) -> Unit,
    onArchive: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var numberText by remember { mutableStateOf((station?.number ?: suggestedNumber).toString()) }
    var name by remember { mutableStateOf(station?.name ?: "") }
    var type by remember { mutableStateOf(station?.type ?: StationType.PS4) }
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

    val number = numberText.trim().toIntOrNull()
    // Whole pounds only: prices never carry piasters.
    val rate = Money.parseWholeMajor(rateText)
    val minimum = if (minimumText.isBlank()) null else Money.parseWholeMajor(minimumText)
    val minimumValid = minimumText.isBlank() || minimum != null
    val busy = station?.activeSessionId != null
    val valid = number != null && number > 0 && name.isNotBlank() &&

        rate != null && rate.isPositive && minimumValid

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(if (station == null) R.string.dialog_station_add else R.string.dialog_station_edit),
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                OutlinedTextField(
                    value = numberText,
                    onValueChange = { numberText = it },
                    label = { Text(stringResource(R.string.field_station_number)) },
                    isError = number == null || number <= 0,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.field_station_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.field_station_type), style = MaterialTheme.typography.labelLarge)
                ChoiceRow(

                    options = StationType.entries,
                    selected = type,
                    label = { it.label() },
                    onSelect = { type = it },
                )
                OutlinedTextField(
                    value = rateText,
                    onValueChange = { rateText = it },
                    label = { Text(stringResource(R.string.field_hourly_rate)) },
                    isError = rate == null || !rate.isPositive,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.field_rounding), style = MaterialTheme.typography.labelLarge)
                ChoiceRow(
                    options = listOf<RoundingPolicy?>(null) + RoundingPolicy.entries,
                    selected = rounding,
                    label = { it.label() },
                    onSelect = { rounding = it },
                )
                OutlinedTextField(
                    value = minimumText,
                    onValueChange = { minimumText = it },
                    label = { Text(stringResource(R.string.field_min_charge)) },
                    isError = !minimumValid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),

                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(stringResource(R.string.field_maintenance))
                    Switch(checked = maintenance, onCheckedChange = { maintenance = it }, enabled = !busy)
                }
                if (busy) {
                    Text(
                        text = stringResource(R.string.station_has_open_session),
                        style = MaterialTheme.typography.bodySmall,
                        color = GameDeskTokens.colors.warning,
                    )
                }
                if (onArchive != null) {
                    TextButton(onClick = onArchive, enabled = !busy) {
                        Text(stringResource(R.string.action_archive_station), color = GameDeskTokens.colors.danger)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    if (number != null && rate != null) {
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
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
