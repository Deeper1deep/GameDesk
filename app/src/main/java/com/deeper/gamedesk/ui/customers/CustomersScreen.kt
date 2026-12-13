package com.deeper.gamedesk.ui.customers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.People
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.ui.common.AppScreenHeader
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.SearchField
import com.deeper.gamedesk.ui.common.StatusPill
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

private sealed interface EditTarget {
    data object New : EditTarget

    data class Existing(val customer: Customer) : EditTarget
}

/**
 * The customers list: a header with the count, a search box, one card per customer with their
 * points, and the add button under the list. Tapping a card opens the same edit form as before;
 * archiving stays inside that form.
 */
@Composable
fun CustomersScreen(viewModel: CustomersViewModel = appViewModel { CustomersViewModel(it) }) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }
    var editing by remember { mutableStateOf<EditTarget?>(null) }
    val tokens = GameDeskTokens.colors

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
                        title = stringResource(R.string.nav_customers),
                        subtitle = stringResource(R.string.customers_count, state.customers.size),
                    )
                }
                item(key = "search") {
                    SearchField(
                        query = state.query,
                        onQueryChange = { viewModel.setQuery(it) },
                        placeholder = stringResource(R.string.field_customer_search),
                    )
                }
                if (state.customers.isEmpty()) {
                    item(key = "empty") {
                        EmptyState(
                            icon = Icons.Rounded.People,
                            title = stringResource(R.string.customers_empty_title),
                            message = stringResource(R.string.customers_empty),
                            actionLabel = stringResource(R.string.action_add_customer),
                            onAction = { editing = EditTarget.New },
                        )
                    }
                } else {
                    items(state.customers, key = { it.id }) { customer ->
                        CustomerRow(
                            customer = customer,
                            pointsColor = tokens.success,
                            onOpen = { editing = EditTarget.Existing(customer) },
                        )
                    }
                }
            }
            // The empty state already offers the same action, so the pinned button only shows
            // once there is a list to sit under.
            if (state.customers.isNotEmpty()) {
                GDButton(
                    text = stringResource(R.string.action_add_customer),
                    onClick = { editing = EditTarget.New },
                    icon = Icons.Rounded.Add,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm, bottom = Spacing.lg),
                )
            }
        }
        SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
    }

    when (val target = editing) {
        null -> Unit
        is EditTarget.New -> CustomerEditDialog(
            customer = null,
            onSave = { draft -> viewModel.add(draft) { editing = null } },
            onArchive = null,
            onDismiss = { editing = null },
        )
        is EditTarget.Existing -> CustomerEditDialog(
            customer = target.customer,
            onSave = { draft -> viewModel.update(target.customer.id, draft) { editing = null } },
            onArchive = { viewModel.archive(target.customer.id) { editing = null } },
            onDismiss = { editing = null },
        )
    }
}

/** One customer: name, phone, note and their points, with the whole card opening the form. */
@Composable
private fun CustomerRow(
    customer: Customer,
    pointsColor: androidx.compose.ui.graphics.Color,
    onOpen: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    GDCard(modifier = Modifier.fillMaxWidth(), onClick = onOpen) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(
                    text = customer.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                )
                if (!customer.phone.isNullOrBlank()) {
                    Text(
                        text = customer.phone,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
                if (!customer.note.isNullOrBlank()) {
                    Text(
                        text = customer.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = stringResource(R.string.label_customer_points, customer.points),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            StatusPill(text = customer.points.toString(), color = pointsColor)
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowLeft,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
            )
        }
    }
}
