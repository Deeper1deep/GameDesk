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
import androidx.compose.material.icons.rounded.LocalShipping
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.ui.common.AppScreenHeader
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.SearchField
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
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    start = Spacing.lg,
                    end = Spacing.lg,
                    top = Spacing.lg,
                    bottom = Spacing.md,
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                item(key = "header") {
                    AppScreenHeader(
                        title = stringResource(R.string.nav_suppliers),
                        subtitle = stringResource(R.string.suppliers_count, state.rows.size),
                    )
                }
                item(key = "search") {
                    SearchField(
                        query = state.query,
                        onQueryChange = { viewModel.setQuery(it) },
                        placeholder = stringResource(R.string.suppliers_search_hint),
                    )
                }
                item(key = "archived") {
                    GDButton(
                        text = stringResource(
                            if (state.showArchived) {
                                R.string.action_show_active_suppliers
                            } else {
                                R.string.action_show_archived_suppliers
                            },
                        ),
                        onClick = { viewModel.toggleArchived() },
                        style = GDButtonStyle.OUTLINE,
                        compact = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (state.rows.isEmpty()) {
                    item(key = "empty") {
                        EmptyState(
                            icon = Icons.Rounded.LocalShipping,
                            title = stringResource(R.string.suppliers_empty_title),
                            message = stringResource(R.string.suppliers_empty),
                            actionLabel = stringResource(R.string.action_add_supplier),
                            onAction = { adding = true },
                        )
                    }
                } else {
                    items(state.rows, key = { it.supplier.id }) { row ->
                        SupplierCard(
                            supplier = row.supplier,
                            balanceMinor = row.balance,
                            onClick = { onOpen(row.supplier) },
                        )
                    }
                }
            }
            if (state.rows.isNotEmpty()) {
                GDButton(
                    text = stringResource(R.string.action_add_supplier),
                    onClick = { adding = true },
                    icon = Icons.Rounded.Add,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm, bottom = Spacing.lg),
                )
            }
        }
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
