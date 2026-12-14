package com.deeper.gamedesk.ui.home

import com.deeper.gamedesk.ui.common.AppSheet
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .clickable(role = Role.Button, onClick = onOpen)
            .heightIn(min = 52.dp)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Icon(
            imageVector = Icons.Rounded.Payments,
            contentDescription = null,
            tint = GameDeskTokens.colors.accentText,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = stringResource(R.string.day_opening_title),
            style = MaterialTheme.typography.titleSmall,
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
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.End,
        )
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

    AppSheet(
        title = stringResource(R.string.day_opening_dialog_title),
        onDismiss = onDismiss,
        primaryLabel = stringResource(R.string.day_opening_confirm),
        onPrimary = { cash?.let { onConfirm(Money(it)) } },
        primaryEnabled = cash != null,
    ) {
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
}
