package com.deeper.gamedesk.ui.reports

import com.deeper.gamedesk.ui.common.AppConfirmDialog
import com.deeper.gamedesk.ui.common.AppSheet
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.CurrencyUtils
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.DebtRow
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.repo.PeriodReport
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

@Composable
private fun Line(label: String, value: String, bold: Boolean = false, valueColor: Color = Color.Unspecified) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, color = valueColor)
    }
}

/** The date picker reports dates as UTC midnight, so they are read back in UTC. */
private fun pickerDate(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()

/** Picks the first and last day of a custom report period. A single tap selects one day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomRangeDialog(
    onConfirm: (start: LocalDate, end: LocalDate) -> Unit,
    onDismiss: () -> Unit,
) {
    val state = rememberDateRangePickerState()
    val startMillis = state.selectedStartDateMillis
    val endMillis = state.selectedEndDateMillis
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = startMillis != null,
                onClick = {
                    if (startMillis != null) {
                        val start = pickerDate(startMillis)
                        onConfirm(start, endMillis?.let { pickerDate(it) } ?: start)
                    }
                },
            ) { Text(stringResource(R.string.action_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    ) {
        DateRangePicker(state = state, modifier = Modifier.height(500.dp))
    }
}

/**
 * Collects (part of) an old debt. The key is created once per dialog, so a double tap on
 * "confirm" cannot record the payment twice.
 */
@Composable
fun DebtPaymentDialog(
    debt: DebtRow,
    symbol: String,
    methods: List<PaymentMethod> = PaymentMethod.entries,
    onConfirm: (amount: Money, method: PaymentMethod, reference: String, idempotencyKey: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val key = remember { UUID.randomUUID().toString() }
    val remainingNow = Money(debt.totalMinor - debt.paidMinor)
    var amountText by remember { mutableStateOf(Formatting.money(remainingNow).replace(",", "")) }
    var method by remember { mutableStateOf(methods.first()) }
    var reference by remember { mutableStateOf("") }

    // Whole pounds only: payments never carry piasters.
    val amount = Money.parseWholeMajor(amountText)
    val valid = amount != null && amount.isPositive && amount <= remainingNow
    val remainingAfter = if (valid && amount != null) remainingNow - amount else remainingNow

    AppSheet(
        title = stringResource(R.string.dialog_debt_title),
        onDismiss = onDismiss,
        primaryLabel = stringResource(R.string.action_confirm_payment),
        onPrimary = { amount?.let { onConfirm(it, method, reference, key) } },
        primaryEnabled = valid,
    ) {
        Line(
            label = debt.customerName ?: stringResource(R.string.report_debt_customer_unknown),
            value = Formatting.moneyWithSymbol(remainingNow, symbol),
            bold = true,
        )
        OutlinedTextField(
            value = amountText,
            onValueChange = { amountText = it },
            label = { Text(stringResource(R.string.label_amount_paid)) },
            isError = !valid,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        ChoiceRow(
            options = methods,
            selected = method,
            label = { it.label() },
            onSelect = { method = it },
        )
        OutlinedTextField(
            value = reference,
            onValueChange = { reference = it },
            label = { Text(stringResource(R.string.field_reference)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Line(stringResource(R.string.label_remaining), Formatting.moneyWithSymbol(remainingAfter, symbol))
    }
}

/**
 * Reopens a closed day: the closing is removed (the original stays in the audit log) so the
 * day can be corrected and closed again. The day takes postings again until it is closed anew.
 */
@Composable
fun ReopenDayDialog(
    date: LocalDate,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppConfirmDialog(
        title = stringResource(R.string.dialog_reopen_day_title, date.toString()),
        message = stringResource(R.string.dialog_reopen_day_text),
        confirmLabel = stringResource(R.string.action_reopen_day),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

/**
 * Closes a day: shows what the system expects in the drawer, asks for the cash really there and
 * shows the difference at once. Only a day that is over can be closed; a closing can be
 * reopened afterwards (see [ReopenDayDialog]) and closed again.
 */
@Composable
fun DayClosingDialog(
    date: LocalDate,
    report: PeriodReport,
    symbol: String,
    openingCashMinor: Long?,
    onConfirm: (actualCash: Money, note: String, openingCash: Money?) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = GameDeskTokens.colors
    var actualText by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var openingText by remember { mutableStateOf("") }

    val actual = Money.parseWholeMajor(actualText)
    // The float recorded for the day, or the one being entered here when the morning was missed.
    val recordedOpening = openingCashMinor?.let { Money(it) }
    val enteredOpening = CurrencyUtils.parseToMinor(openingText)
    val opening = recordedOpening ?: enteredOpening?.let { Money(it) } ?: Money.ZERO
    val expected = report.expectedCash + opening

    AppSheet(
        title = stringResource(R.string.dialog_closing_title, date.toString()),
        onDismiss = onDismiss,
        primaryLabel = stringResource(R.string.closing_confirm),
        onPrimary = {
            actual?.let {
                onConfirm(
                    it,
                    note,
                    if (recordedOpening == null) enteredOpening?.let { o -> Money(o) } else null,
                )
            }
        },
        primaryEnabled = actual != null,
    ) {
        Line(stringResource(R.string.report_total_sales), Formatting.moneyWithSymbol(report.totalSales, symbol))
        Line(stringResource(R.string.report_collected), Formatting.moneyWithSymbol(report.collected, symbol))
        Line(stringResource(R.string.report_expenses), Formatting.moneyWithSymbol(report.expenses, symbol))
        Line(stringResource(R.string.report_outstanding), Formatting.moneyWithSymbol(report.outstanding, symbol))
        if (recordedOpening != null) {
            Line(
                label = stringResource(R.string.closing_opening_cash),
                value = Formatting.moneyWithSymbol(recordedOpening, symbol),
            )
        } else {
            OutlinedTextField(
                value = openingText,
                onValueChange = { openingText = it },
                label = { Text(stringResource(R.string.closing_opening_optional)) },
                isError = openingText.isNotBlank() && enteredOpening == null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.closing_opening_missing),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.warning,
            )
        }
        Line(
            label = stringResource(R.string.closing_expected_cash),
            value = Formatting.moneyWithSymbol(expected, symbol),
            bold = true,
        )
        if (report.openSessions > 0) {
            Text(
                text = stringResource(R.string.closing_warning_open_sessions, report.openSessions),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.warning,
            )
        }
        OutlinedTextField(
            value = actualText,
            onValueChange = { actualText = it },
            label = { Text(stringResource(R.string.closing_actual_cash)) },
            isError = actualText.isNotBlank() && actual == null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        if (actual != null) {
            val difference = actual - expected
            Line(
                label = stringResource(R.string.closing_difference),
                value = Formatting.moneyWithSymbol(difference, symbol),
                bold = true,
                valueColor = if (difference.isZero) tokens.success else tokens.warning,
            )
        }
        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text(stringResource(R.string.closing_note)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

