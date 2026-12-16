package com.deeper.gamedesk.ui.sales

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Receipt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.receipt.ReceiptActionsSheet
import com.deeper.gamedesk.ui.receipt.rememberReceiptCsvHeaders
import com.deeper.gamedesk.ui.receipt.rememberReceiptLabels
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.AppSheet
import com.deeper.gamedesk.ui.common.CardTone
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.KeyValueRow
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Sizes
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * The summary shown only after the repository confirmed the sale: the receipt number and time, what
 * was sold, the discount, the total, how it was paid, how much was paid and how much is still owed.
 * The lines come from the saved sale itself, not from the cart.
 */
@Composable
internal fun PosReceiptSheet(
    done: CompletedCheckout,
    symbol: String,
    logoUri: String?,
    onDismiss: () -> Unit,
) {
    val tokens = GameDeskTokens.colors
    val scheme = MaterialTheme.colorScheme
    val receipt = done.receipt
    var invoiceOpen by remember { mutableStateOf(false) }

    AppSheet(
        title = stringResource(R.string.pos_sale_done),
        subtitle = stringResource(R.string.pos_receipt_number, receipt?.reference ?: "#${done.saleId}"),
        onDismiss = onDismiss,
        primaryLabel = stringResource(R.string.pos_new_sale),
        onPrimary = onDismiss,
        secondaryLabel = stringResource(R.string.ds_close),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Box(
                modifier = Modifier
                    .size(Sizes.emptyStateBadge)
                    .clip(CircleShape)
                    .background(tokens.success.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = tokens.success,
                    modifier = Modifier.size(Sizes.iconMd * 2),
                )
            }
            if (receipt != null) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.pos_receipt_time),
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSurfaceVariant,
                    )
                    Text(
                        text = Formatting.dateTime(receipt.dateTimeMillis),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface,
                    )
                }
            }
        }

        if (receipt == null) {
            Text(
                text = stringResource(R.string.pos_receipt_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        } else {
            GDCard(modifier = Modifier.fillMaxWidth(), tone = CardTone.RAISED, contentPadding = Spacing.md, spacing = Spacing.xs) {
                receipt.lines.forEach { line ->
                    KeyValueRow(
                        label = "${line.label} × ${line.quantity}",
                        value = Formatting.moneyWithSymbol(line.amount, symbol),
                    )
                }
                HorizontalDivider(color = tokens.cardBorder)
                if (receipt.discount.isPositive) {
                    KeyValueRow(
                        label = stringResource(R.string.receipt_discount),
                        value = Formatting.moneyWithSymbol(receipt.discount, symbol),
                    )
                }
                KeyValueRow(
                    label = stringResource(R.string.label_total),
                    value = Formatting.moneyWithSymbol(done.total, symbol),
                    emphasized = true,
                )
            }
            val customer = receipt.customerName
            if (!customer.isNullOrBlank()) {
                KeyValueRow(label = stringResource(R.string.pos_receipt_customer), value = customer)
            }
            val method = receipt.paymentMethod
            if (method != null) {
                KeyValueRow(label = stringResource(R.string.receipt_payment_method), value = method.label())
            }
        }
        KeyValueRow(
            label = stringResource(R.string.pos_paid_now),
            value = Formatting.moneyWithSymbol(done.paid, symbol),
        )
        KeyValueRow(
            label = stringResource(R.string.label_remaining),
            value = Formatting.moneyWithSymbol(done.remaining, symbol),
            valueColor = if (done.remaining.isPositive) tokens.warning else scheme.onSurface,
        )
        if (receipt != null) {
            GDButton(
                text = stringResource(R.string.pos_invoice),
                onClick = { invoiceOpen = true },
                modifier = Modifier.fillMaxWidth(),
                style = GDButtonStyle.SECONDARY,
                icon = Icons.Rounded.Receipt,
            )
        }
    }

    if (invoiceOpen && receipt != null) {
        ReceiptActionsSheet(
            model = receipt,
            labels = rememberReceiptLabels(),
            paymentMethodLabel = receipt.paymentMethod?.label(),
            symbol = symbol,
            csvHeaders = rememberReceiptCsvHeaders(),
            logoUri = logoUri,
            onDismiss = { invoiceOpen = false },
        )
    }
}
