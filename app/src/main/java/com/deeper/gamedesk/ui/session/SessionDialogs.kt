package com.deeper.gamedesk.ui.session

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.repo.FinishedSession
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.home.StationCard
import com.deeper.gamedesk.ui.theme.Spacing
import java.util.UUID

private const val MAX_CUSTOM_MINUTES = 1_440 // one day

/**
 * Starts a session. The duration is either "open" (no limit), one of the quick choices, or a
 * number of minutes typed by the owner. A planned session stops by itself at its planned end
 * and never bills past it unless it is extended.
 *
 * The customer can be picked from the existing customers ([customers]) or typed freehand.
 * Picking a customer fills the name field with their name and links the session to their
 * record (their payments earn loyalty points); the name stays editable afterwards, and
 * the link is what the points follow, not the typed name. "بدون زبون" clears the pick
 * and leaves a walk-in session with no customer record.
 */
@Composable
fun StartSessionDialog(
    stationName: String,
    customers: List<Customer>,
    onConfirm: (customerId: Long?, customerName: String, plannedMinutes: Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var selectedCustomer by remember { mutableStateOf<Customer?>(null) }
    var customerSearch by remember { mutableStateOf("") }
    var chosenMinutes by remember { mutableStateOf<Int?>(null) }
    var customText by remember { mutableStateOf("") }

    val custom = customText.trim().toIntOrNull()
    val customValid = customText.isBlank() || (custom != null && custom in 1..MAX_CUSTOM_MINUTES)
    val plannedMinutes: Int? = if (customText.isBlank()) chosenMinutes else custom
    // A plain substring match on name or phone; an empty search shows the first few
    // customers so the picker is useful without typing.
    val matches = remember(customers, customerSearch) {
        val query = customerSearch.trim()
        customers.filter {
            query.isBlank() ||
                it.name.contains(query, ignoreCase = true) ||
                (it.phone?.contains(query, ignoreCase = true) == true)
        }.take(8)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_start_title, stationName)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.field_customer_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.customer_pick_title), style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(
                    value = customerSearch,
                    onValueChange = { customerSearch = it },
                    label = { Text(stringResource(R.string.customer_pick_search_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (selectedCustomer != null) {
                    TextButton(
                        onClick = {
                            selectedCustomer = null
                            customerSearch = ""
                        },
                    ) { Text(stringResource(R.string.customer_pick_none)) }
                }
                if (matches.isEmpty()) {
                    Text(
                        text = stringResource(R.string.customer_pick_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                matches.forEach { customer ->
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(customer.name, fontWeight = FontWeight.Bold)
                            Text(
                                text = listOfNotNull(
                                    customer.phone,
                                    stringResource(R.string.label_customer_points, customer.points),
                                ).joinToString(" • "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            enabled = selectedCustomer?.id != customer.id,
                            onClick = {
                                selectedCustomer = customer
                                name = customer.name
                            },
                        ) {
                            Text(
                                stringResource(
                                    if (selectedCustomer?.id == customer.id) {
                                        R.string.customer_pick_chosen
                                    } else {
                                        R.string.customer_pick_choose
                                    },
                                ),
                            )
                        }
                    }
                }
                Text(stringResource(R.string.field_duration), style = MaterialTheme.typography.labelLarge)
                ChoiceRow(
                    options = listOf<Int?>(null, 30, 60, 90, 120),
                    // While a custom number is typed, no quick choice is highlighted.
                    selected = if (customText.isBlank()) chosenMinutes else -1,
                    label = { minutes ->
                        when (minutes) {
                            null -> stringResource(R.string.duration_open)
                            30 -> stringResource(R.string.duration_30)
                            60 -> stringResource(R.string.duration_60)
                            90 -> stringResource(R.string.duration_90)
                            120 -> stringResource(R.string.duration_120)
                            else -> minutes.toString()
                        }
                    },
                    onSelect = {
                        chosenMinutes = it
                        customText = ""
                    },
                )
                OutlinedTextField(
                    value = customText,
                    onValueChange = { customText = it },
                    label = { Text(stringResource(R.string.field_custom_minutes)) },
                    isError = !customValid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = customValid,
                onClick = { onConfirm(selectedCustomer?.id, name, plannedMinutes) },
            ) { Text(stringResource(R.string.action_start)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * Extends a planned session: 30 minutes, one hour, or a custom number of minutes. The added
 * time counts from the planned end, not from now — extending a session 30 minutes into a
 * 60-minute plan by 30 minutes makes a 90-minute plan. The session itself is not resumed
 * here: a session stopped at its planned end stays stopped until the owner resumes it.
 */
@Composable
fun ExtendSessionDialog(
    stationName: String,
    plannedMillis: Long,
    remainingMillis: Long,
    onConfirm: (addedMinutes: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var chosenMinutes by remember { mutableStateOf<Int?>(30) }
    var customText by remember { mutableStateOf("") }

    val custom = customText.trim().toIntOrNull()
    val customValid = customText.isBlank() || (custom != null && custom in 1..MAX_CUSTOM_MINUTES)
    val addedMinutes: Int? = if (customText.isBlank()) chosenMinutes else custom

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_extend_title, stationName)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                SummaryLine(stringResource(R.string.label_current_plan), Formatting.duration(plannedMillis))
                if (remainingMillis > 0) {
                    SummaryLine(
                        stringResource(R.string.label_time_left),
                        Formatting.duration(remainingMillis),
                    )
                } else {
                    SummaryLine(
                        stringResource(R.string.label_time_up),
                        "+" + Formatting.duration(-remainingMillis),
                    )
                }
                Text(stringResource(R.string.field_extend_by), style = MaterialTheme.typography.labelLarge)
                ChoiceRow(
                    options = listOf<Int?>(30, 60),
                    // While a custom number is typed, no quick choice is highlighted.
                    selected = if (customText.isBlank()) chosenMinutes else -1,
                    label = { minutes ->
                        when (minutes) {
                            30 -> stringResource(R.string.duration_30)
                            60 -> stringResource(R.string.duration_60)
                            else -> minutes.toString()
                        }
                    },
                    onSelect = {
                        chosenMinutes = it
                        customText = ""
                    },
                )
                OutlinedTextField(
                    value = customText,
                    onValueChange = { customText = it },
                    label = { Text(stringResource(R.string.field_custom_minutes)) },
                    isError = !customValid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = customValid && addedMinutes != null,
                onClick = { addedMinutes?.let(onConfirm) },
            ) { Text(stringResource(R.string.action_extend)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun SummaryLine(label: String, value: String, bold: Boolean = false) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
    }
}

/**
 * Shows the live bill (the card keeps updating while the dialog is open): play time plus the
 * products on the session, with an optional discount applied to the whole. The final amounts are
 * recomputed by the database when the session is finished.
 */
@Composable
fun FinishSessionDialog(
    card: StationCard,
    symbol: String,
    onConfirm: (discount: Money) -> Unit,
    onDismiss: () -> Unit,
    canDiscount: Boolean = true,
) {
    var discountText by remember { mutableStateOf("") }
    val discount = if (discountText.isBlank()) Money.ZERO else Money.parseWholeMajor(discountText)
    val play = Money(card.playChargeMinor)
    val items = Money(card.itemsMinor)
    val subtotal = play + items
    val discountValid = discount != null && discount <= subtotal
    val total = if (discountValid && discount != null) subtotal - discount else subtotal

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_finish_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                SummaryLine(stringResource(R.string.label_duration), Formatting.duration(card.activeMillis))
                SummaryLine(stringResource(R.string.label_play_charge), Formatting.moneyWithSymbol(play, symbol))
                if (items.isPositive) {
                    SummaryLine(stringResource(R.string.label_items_total), Formatting.moneyWithSymbol(items, symbol))
                }
                if (canDiscount) OutlinedTextField(
                    value = discountText,
                    onValueChange = { discountText = it },
                    label = { Text(stringResource(R.string.field_discount)) },
                    isError = !discountValid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                SummaryLine(stringResource(R.string.label_total), Formatting.moneyWithSymbol(total, symbol), bold = true)
            }
        },
        confirmButton = {
            TextButton(
                enabled = discountValid,
                onClick = { onConfirm(discount ?: Money.ZERO) },
            ) { Text(stringResource(R.string.action_finish)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * Records a payment against a finished session. Paying less than the total leaves the rest as
 * debt; paying more shows the change owed back to the customer; dismissing leaves the whole
 * bill as debt. The amount is a whole number of pounds. The key is generated once per dialog
 * so a double tap on "confirm" can never record the payment twice.
 */
@Composable
fun PaymentDialog(
    finished: FinishedSession,
    symbol: String,
    methods: List<PaymentMethod> = PaymentMethod.entries,
    onConfirm: (amount: Money, method: PaymentMethod, reference: String, idempotencyKey: String, tip: Boolean) -> Unit,
    onLater: () -> Unit,
) {
    val key = remember { UUID.randomUUID().toString() }
    var amountText by remember { mutableStateOf(Formatting.money(finished.total).replace(",", "")) }
    var method by remember { mutableStateOf(methods.first()) }
    var reference by remember { mutableStateOf("") }
    var tip by remember { mutableStateOf(false) }

    val amount = Money.parseWholeMajor(amountText)
    val valid = amount != null && amount.isPositive
    val difference = if (amount != null) finished.total - amount else finished.total

    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(stringResource(R.string.dialog_payment_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                SummaryLine(stringResource(R.string.label_duration), Formatting.duration(finished.activeMillis))
                if (finished.itemsTotal.isPositive) {
                    SummaryLine(
                        stringResource(R.string.label_play_charge),
                        Formatting.moneyWithSymbol(finished.playCharge, symbol),
                    )
                    SummaryLine(
                        stringResource(R.string.label_items_total),
                        Formatting.moneyWithSymbol(finished.itemsTotal, symbol),
                    )
                }
                SummaryLine(stringResource(R.string.label_total), Formatting.moneyWithSymbol(finished.total, symbol), bold = true)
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
                if (difference.isNegative) {
                    SummaryLine(
                        stringResource(R.string.label_change),
                        Formatting.moneyWithSymbol(Money(-difference.minor), symbol),
                    )
                    // Overpay: give the change back, or keep it as a tip for the shop.
                    ChoiceRow(
                        options = listOf(false, true),
                        selected = tip,
                        label = {
                            stringResource(if (it) R.string.action_tip else R.string.action_return_change)
                        },
                        onSelect = { tip = it },
                    )
                } else {
                    SummaryLine(
                        stringResource(R.string.label_remaining),
                        Formatting.moneyWithSymbol(difference, symbol),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = { amount?.let { onConfirm(it, method, reference, key, tip && difference.isNegative) } },
            ) { Text(stringResource(R.string.action_confirm_payment)) }
        },
        dismissButton = {
            TextButton(onClick = onLater) { Text(stringResource(R.string.action_pay_later)) }
        },
    )
}
