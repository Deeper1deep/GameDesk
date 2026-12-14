package com.deeper.gamedesk.ui.products

import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.runtime.saveable.rememberSaveable
import com.deeper.gamedesk.ui.common.CenteredContent
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.SearchField
import com.deeper.gamedesk.ui.common.Monogram
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.StatusPill
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

private sealed interface ProductEdit {
    data object New : ProductEdit

    data class Existing(val product: Product) : ProductEdit
}

@Composable
fun ProductsScreen(viewModel: ProductsViewModel = appViewModel { ProductsViewModel(it) }) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }
    var editing by remember { mutableStateOf<ProductEdit?>(null) }
    var stockFor by remember { mutableStateOf<Product?>(null) }
    val symbol = state.currencySymbol.ifBlank { stringResource(R.string.default_currency_symbol) }

    var query by rememberSaveable { mutableStateOf("") }
    val shown = state.products.filter {
        query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) ||
            it.category.contains(query.trim(), ignoreCase = true)
    }

    CenteredContent {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            if (state.products.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Rounded.Inventory2,
                        title = stringResource(R.string.products_empty_title),
                        message = stringResource(R.string.products_empty),
                    )
                }
            } else {
                item(key = "search") {
                    SearchField(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = stringResource(R.string.product_pick_search_hint),
                    )
                }
                if (shown.isEmpty()) {
                    item(key = "no-results") {
                        Text(
                            text = stringResource(R.string.product_pick_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(shown, key = { it.id }) { product ->
                ProductRow(
                    product = product,
                    symbol = symbol,
                    canManage = state.canManage,
                    onEdit = { editing = ProductEdit.Existing(product) },
                    onStock = { stockFor = product },
                )
            }
        }
        if (state.canManage) ExtendedFloatingActionButton(
            onClick = { editing = ProductEdit.New },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(Spacing.lg),
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
            text = { Text(stringResource(R.string.action_add_product)) },
        )
        SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
    }

    when (val target = editing) {
        null -> Unit
        is ProductEdit.New -> ProductEditDialog(
            product = null,
            onSave = { draft -> viewModel.add(draft) { editing = null } },
            onToggleActive = null,
            onDismiss = { editing = null },
        )
        is ProductEdit.Existing -> ProductEditDialog(
            product = target.product,
            onSave = { draft -> viewModel.update(target.product.id, draft) { editing = null } },
            onToggleActive = {
                viewModel.setActive(target.product.id, !target.product.active) { editing = null }
            },
            onDismiss = { editing = null },
        )
    }

    stockFor?.let { product ->
        StockDialog(
            product = product,
            onConfirm = { delta, note ->
                viewModel.adjustStock(product.id, delta, note) { stockFor = null }
            },
            onDismiss = { stockFor = null },
        )
    }
}

@Composable
private fun ProductRow(
    product: Product,
    symbol: String,
    canManage: Boolean,
    onEdit: () -> Unit,
    onStock: () -> Unit,
) {
    val tokens = GameDeskTokens.colors
    val low = product.trackStock && product.stockQty <= product.lowStockThreshold

    GDCard(modifier = Modifier.fillMaxWidth(), onClick = if (canManage) onEdit else null) {
        val stockText = if (product.trackStock) {
            stringResource(R.string.label_stock_qty, product.stockQty)
        } else {
            stringResource(R.string.label_stock_untracked)
        }
        // One compact row: name and "category • stock" on the start side, price and any warning
        // pill on the end side, so a product no longer takes four stacked lines.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Monogram(product.name)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = product.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (product.active) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Text(
                    text = listOf(product.category, stockText).filter { it.isNotBlank() }.joinToString(" • "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Text(
                    text = Formatting.moneyWithSymbol(Money(product.priceMinor), symbol),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (!product.active) {
                    StatusPill(stringResource(R.string.label_product_inactive), tokens.danger)
                } else if (low) {
                    StatusPill(stringResource(R.string.label_low_stock), tokens.warning)
                }
            }
        }
        if (canManage) Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            TextButton(onClick = onEdit) { Text(stringResource(R.string.action_edit)) }
            if (product.trackStock) {
                TextButton(onClick = onStock) { Text(stringResource(R.string.action_adjust_stock)) }
            }
        }
    }
}
