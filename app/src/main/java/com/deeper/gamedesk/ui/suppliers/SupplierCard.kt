package com.deeper.gamedesk.ui.suppliers

import com.deeper.gamedesk.ui.common.Monogram
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.CurrencyUtils
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.StatusPill

/** One supplier row in the list: name, phone, and the outstanding balance. */
@Composable
fun SupplierCard(
    supplier: Supplier,
    balanceMinor: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GDCard(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Monogram(supplier.name)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = supplier.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                supplier.phone?.let { phone ->
                    Text(
                        text = phone,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (supplier.isArchived) {
                    StatusPill(
                        text = stringResource(R.string.label_supplier_archived),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = stringResource(R.string.label_supplier_balance, CurrencyUtils.format(balanceMinor)),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (balanceMinor > 0) GameDeskTokens.colors.warning else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
