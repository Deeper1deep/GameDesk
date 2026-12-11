package com.deeper.gamedesk.ui.suppliers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.Spacing

/** The suppliers list: search, archived toggle, balance per row, add/edit/archive. */
@Composable
fun SupplierListScreen(
    onOpen: (Supplier) -> Unit,
    viewModel: SupplierListViewModel = appViewModel { SupplierListViewModel(it) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messagesFlow.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }
    var adding by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            OutlinedTextField(
                value = state.query,
                onValueChange = { viewModel.setQuery(it) },
                label = { Text(stringResource(R.string.suppliers_search_hint)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            )
            TextButton(
                onClick = { viewModel.toggleArchived() },
                modifier = Modifier.padding(horizontal = Spacing.lg),
            ) {
                Text(
                    text = stringResource(
                        if (state.showArchived) {
                            R.string.action_show_active_suppliers
                        } else {
                            R.string.action_show_archived_suppliers
                        },
                    ),
                )
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    start = Spacing.lg,
                    end = Spacing.lg,
                    bottom = 96.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                if (state.rows.isEmpty()) {
                    item {
                        Text(
                            text = stringResource(R.string.suppliers_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
                items(state.rows, key = { it.supplier.id }) { row ->
                    SupplierCard(
                        supplier = row.supplier,
                        balanceMinor = row.balance,
                        onClick = { onOpen(row.supplier) },
                    )
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { adding = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(Spacing.lg),
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
            text = { Text(stringResource(R.string.action_add_supplier)) },
        )
        SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
    }

    if (adding) {
        SupplierEditDialog(
            supplier = null,
            onSave = { draft -> viewModel.add(draft) { adding = false } },
            onArchive = null,
            onDismiss = { adding = false },
        )
    }
}
