package com.deeper.gamedesk.ui.sales

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.ui.common.AppSheet
import com.deeper.gamedesk.ui.common.CardTone
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.GDTextField
import com.deeper.gamedesk.ui.common.KeyValueRow
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Sizes
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * The payment step: how much is collected now (all, part, or none and the rest stays as a debt),
 * by which of the shop's enabled methods, and for which customer. The numbers are PosLogic's
 * [quoteCheckout]; confirming hands a [CheckoutRequest] to the view model, which records the sale.
 * [errorRes] is the reason the repository refused the last attempt (for example a mirror device,
 * which can only read). It is shown here and nothing is retried on its own.
 */
@Composable
internal fun PosPaymentSheet(
    lines: List<CartLine>,
    state: PosUiState,
    discountText: String,
    errorRes: Int?,
    onConfirm: (CheckoutRequest) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = GameDeskTokens.colors
    val scheme = MaterialTheme.colorScheme
    val symbol = state.currencySymbol.ifBlank { stringResource(R.string.default_currency_symbol) }

    var plan by rememberSaveable { mutableStateOf(PaymentPlan.FULL) }
    var amountText by rememberSaveable { mutableStateOf("") }
    var methodChoice by rememberSaveable { mutableStateOf<PaymentMethod?>(null) }
    var reference by rememberSaveable { mutableStateOf("") }
    var receivedText by rememberSaveable { mutableStateOf("") }
    var customerName by rememberSaveable { mutableStateOf("") }
    var customerId by rememberSaveable { mutableStateOf<Long?>(null) }

    val method = methodChoice?.takeIf { it in state.methods } ?: state.methods.first()
    val quote = quoteCheckout(lines.subtotal(), discountText, plan, amountText, state.canDiscount)
    val collectsNow = plan != PaymentPlan.LATER
    val suggestions = if (customerId == null) state.customers.matching(customerName) else emptyList()

    AppSheet(
        title = stringResource(R.string.pos_pay_title),
        subtitle = stringResource(R.string.pos_pay_subtitle, Formatting.moneyWithSymbol(quote.total, symbol)),
        onDismiss = onDismiss,
        primaryLabel = stringResource(R.string.pos_confirm_sale),
        onPrimary = {
            onConfirm(
                quote.toRequest(
                    method = method,
                    reference = if (method == PaymentMethod.CASH) "" else reference,
                    customerName = customerName,
                    customerId = customerId,
                ),
            )
        },
        primaryEnabled = quote.valid && !state.processing,
        primaryLoading = state.processing,
    ) {
        if (errorRes != null) {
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
                Text(
                    text = stringResource(errorRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.danger,
                )
            }
        }

        GDCard(modifier = Modifier.fillMaxWidth(), tone = CardTone.RAISED, contentPadding = Spacing.md, spacing = Spacing.xs) {
            KeyValueRow(
                label = stringResource(R.string.label_total),
                value = Formatting.moneyWithSymbol(quote.total, symbol),
                emphasized = true,
            )
            KeyValueRow(
                label = stringResource(R.string.pos_paid_now),
                value = Formatting.moneyWithSymbol(quote.paid, symbol),
            )
            KeyValueRow(
                label = stringResource(R.string.label_remaining),
                value = Formatting.moneyWithSymbol(quote.remaining, symbol),
                valueColor = if (quote.remaining.isPositive) tokens.warning else scheme.onSurface,
            )
        }

        ChoiceRow(
            options = PaymentPlan.entries,
            selected = plan,
            label = {
                stringResource(
                    when (it) {
                        PaymentPlan.FULL -> R.string.pos_plan_full
                        PaymentPlan.PARTIAL -> R.string.pos_plan_partial
                        PaymentPlan.LATER -> R.string.action_pay_later
                    },
                )
            },
            onSelect = { plan = it },
        )

        if (plan == PaymentPlan.PARTIAL) {
            val amountError = when {
                amountText.isBlank() -> null
                CheckoutProblem.BAD_AMOUNT in quote.problems -> stringResource(R.string.pos_err_amount_bad)
                CheckoutProblem.AMOUNT_TOO_BIG in quote.problems -> stringResource(R.string.pos_err_amount_big)
                else -> null
            }
            GDTextField(
                value = amountText,
                onValueChange = { amountText = it },
                label = stringResource(R.string.pos_amount_paid),
                error = amountError,
                keyboardType = KeyboardType.Number,
                suffix = symbol,
            )
        }

        if (collectsNow) {
            Text(
                text = stringResource(R.string.pos_method_label),
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant,
            )
            ChoiceRow(
                options = state.methods,
                selected = method,
                label = { it.label() },
                onSelect = { methodChoice = it },
            )
            if (method == PaymentMethod.CASH && quote.paid.isPositive) {
                GDTextField(
                    value = receivedText,
                    onValueChange = { receivedText = it },
                    label = stringResource(R.string.pos_cash_received),
                    keyboardType = KeyboardType.Number,
                    suffix = symbol,
                )
                when (val change = cashChange(receivedText, quote.paid)) {
                    CashChange.NotEntered -> Unit
                    CashChange.Invalid -> Text(
                        text = stringResource(R.string.pos_change_invalid),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.danger,
                    )
                    is CashChange.GiveBack -> Text(
                        text = stringResource(R.string.pos_change_due, Formatting.moneyWithSymbol(change.change, symbol)),
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.success,
                    )
                    is CashChange.Short -> Text(
                        text = stringResource(R.string.pos_change_short, Formatting.moneyWithSymbol(change.missing, symbol)),
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.danger,
                    )
                }
            }
            if (method != PaymentMethod.CASH) {
                GDTextField(
                    value = reference,
                    onValueChange = { reference = it },
                    label = stringResource(R.string.field_reference),
                )
            }
        }

        val linked = state.customers.firstOrNull { it.id == customerId }
        if (linked != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.pos_customer_linked, linked.name),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    customerId = null
                    customerName = ""
                }) {
                    Text(text = stringResource(R.string.pos_customer_unlink), style = MaterialTheme.typography.labelLarge)
                }
            }
        } else {
            GDTextField(
                value = customerName,
                onValueChange = { customerName = it },
                label = stringResource(R.string.field_customer_name),
                imeAction = ImeAction.Done,
            )
            suggestions.forEach { customer ->
                TextButton(
                    onClick = {
                        customerId = customer.id
                        customerName = customer.name
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = customer.name + (customer.phone?.let { "  $it" } ?: ""),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        if (quote.remaining.isPositive && customerName.isBlank() && customerId == null) {
            Text(
                text = stringResource(R.string.pos_debt_name_hint),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.warning,
            )
        }
    }
}
