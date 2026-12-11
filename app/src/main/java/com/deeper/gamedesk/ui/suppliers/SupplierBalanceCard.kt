package com.deeper.gamedesk.ui.suppliers

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.CurrencyUtils
import com.deeper.gamedesk.ui.common.GDCard

/** The three supplier totals on the details screen: outstanding balance, total purchases, total payments. */
@Composable
fun SupplierBalanceCard(
    totalPurchasesMinor: Long,
    totalPaymentsMinor: Long,
    modifier: Modifier = Modifier,
) {
    val outstanding = totalPurchasesMinor - totalPaymentsMinor
    GDCard(modifier = modifier.fillMaxWidth()) {
        Column {
            Text(
                text = stringResource(R.string.label_supplier_outstanding),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = CurrencyUtils.format(outstanding),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.label_supplier_total_purchases),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = CurrencyUtils.format(totalPurchasesMinor),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.label_supplier_total_payments),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = CurrencyUtils.format(totalPaymentsMinor),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
