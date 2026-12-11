package com.deeper.gamedesk.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.CurrencyUtils
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * The home card for the cash the drawer starts the day with. It shows today's float, or says it
 * was not recorded yet, and opens [DayOpeningDialog] to enter or correct it.
 */
@Composable
fun DayOpeningCard(
    openingCashMinor: Long?,
    symbol: String,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GDCard(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.day_opening_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (openingCashMinor == null) {
                        stringResource(R.string.day_opening_not_recorded)
                    } else {
                        stringResource(
                            R.string.day_opening_recorded,
                            Formatting.moneyWithSymbol(Money(openingCashMinor), symbol),
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Records the float for today. Two decimals, integer piastres: the drawer can hold 500.50 just
 * as easily as 500. A negative amount is refused before it reaches the repository.
 */
@Composable
fun DayOpeningDialog(
    symbol: String,
    currentMinor: Long?,
    onConfirm: (Money) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember {
        mutableStateOf(currentMinor?.let { CurrencyUtils.toMajor(it).toPlainString() } ?: "")
    }
    val cash = CurrencyUtils.parseToMinor(text)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.day_opening_dialog_title)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.day_opening_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.day_opening_field)) },
                    isError = text.isNotBlank() && cash == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = Spacing.sm),
                )
                if (cash != null) {
                    Text(
                        text = Formatting.moneyWithSymbol(Money(cash), symbol),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = cash != null,
                onClick = { cash?.let { onConfirm(Money(it)) } },
            ) { Text(stringResource(R.string.day_opening_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
