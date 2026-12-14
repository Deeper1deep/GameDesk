package com.deeper.gamedesk.ui.expenses

import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Receipt
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.ui.graphics.vector.ImageVector
import com.deeper.gamedesk.ui.common.CenteredContent
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.IconBadge
import com.deeper.gamedesk.ui.common.AppSheet
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Expense
import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.repo.ExpenseDraft
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.StatTile
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing
import java.time.Instant
import java.time.ZoneId

private sealed interface ExpenseEdit {
    data object New : ExpenseEdit

    data class Existing(val expense: Expense) : ExpenseEdit
}

@Composable
private fun ExpenseCategory.displayName(): String = stringResource(
    when (this) {
        ExpenseCategory.ELECTRICITY -> R.string.expense_electricity
        ExpenseCategory.RENT -> R.string.expense_rent
        ExpenseCategory.MAINTENANCE -> R.string.expense_maintenance
        ExpenseCategory.PURCHASES -> R.string.expense_purchases
        ExpenseCategory.SALARIES -> R.string.expense_salaries
        ExpenseCategory.OTHER -> R.string.expense_other
    },
)

private fun ExpenseCategory.icon(): ImageVector = when (this) {
    ExpenseCategory.ELECTRICITY -> Icons.Rounded.Bolt
    ExpenseCategory.RENT -> Icons.Rounded.Home
    ExpenseCategory.MAINTENANCE -> Icons.Rounded.Build
    ExpenseCategory.PURCHASES -> Icons.Rounded.ShoppingCart
    ExpenseCategory.SALARIES -> Icons.Rounded.Badge
    ExpenseCategory.OTHER -> Icons.Rounded.Receipt
}

private fun timeText(millis: Long): String {
    val time = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalTime()
    return time.hour.toString().padStart(2, '0') + ":" + time.minute.toString().padStart(2, '0')
}

@Composable
fun ExpensesScreen(viewModel: ExpensesViewModel = appViewModel { ExpensesViewModel(it) }) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }
    var editing by remember { mutableStateOf<ExpenseEdit?>(null) }
    val symbol = state.currencySymbol.ifBlank { stringResource(R.string.default_currency_symbol) }

    CenteredContent {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            item {
                StatTile(
                    label = stringResource(R.string.expenses_today_total),
                    value = Formatting.moneyWithSymbol(Money(state.totalMinor), symbol),
                    accent = GameDeskTokens.colors.danger,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (state.expenses.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Rounded.Receipt,
                        title = stringResource(R.string.expenses_empty_title),
                        message = stringResource(R.string.expenses_empty),
                    )
                }
            }
            items(state.expenses, key = { it.id }) { expense ->
                GDCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = if (state.canRecord) ({ editing = ExpenseEdit.Existing(expense) }) else null,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                    ) {
                        IconBadge(expense.category.icon())
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = expense.category.displayName(),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = listOfNotNull(expense.note?.takeIf { it.isNotBlank() }, timeText(expense.spentAtWall))
                                    .joinToString(" • "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = Formatting.moneyWithSymbol(Money(expense.amountMinor), symbol),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        }
        if (state.canRecord) ExtendedFloatingActionButton(
            onClick = { editing = ExpenseEdit.New },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(Spacing.lg),
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
            text = { Text(stringResource(R.string.action_add_expense)) },
        )
        SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
    }

    when (val target = editing) {
        null -> Unit
        is ExpenseEdit.New -> ExpenseDialog(
            expense = null,
            onSave = { draft -> viewModel.add(draft) { editing = null } },
            onVoid = null,
            onDismiss = { editing = null },
        )
        is ExpenseEdit.Existing -> ExpenseDialog(
            expense = target.expense,
            onSave = { draft -> viewModel.update(target.expense.id, draft) { editing = null } },
            onVoid = { viewModel.void(target.expense.id) { editing = null } },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun ExpenseDialog(
    expense: Expense?,
    onSave: (ExpenseDraft) -> Unit,
    onVoid: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var category by remember { mutableStateOf(expense?.category ?: ExpenseCategory.OTHER) }
    var amountText by remember {
        mutableStateOf(expense?.let { Formatting.money(Money(it.amountMinor)).replace(",", "") } ?: "")
    }
    var note by remember { mutableStateOf(expense?.note ?: "") }

    val amount = Money.parseWholeMajor(amountText)
    val valid = amount != null && amount.isPositive

    AppSheet(
        title = stringResource(if (expense == null) R.string.dialog_expense_add else R.string.dialog_expense_edit),
        onDismiss = onDismiss,
        primaryLabel = stringResource(R.string.action_save),
        onPrimary = {
            if (amount != null) onSave(ExpenseDraft(category, amount.minor, note))
        },
        primaryEnabled = valid,
    ) {
        Text(stringResource(R.string.field_expense_category), style = MaterialTheme.typography.labelLarge)
        ChoiceRow(
            options = ExpenseCategory.entries,
            selected = category,
            label = { it.displayName() },
            onSelect = { category = it },
        )
        OutlinedTextField(
            value = amountText,
            onValueChange = { amountText = it },
            label = { Text(stringResource(R.string.field_expense_amount)) },
            isError = !valid,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text(stringResource(R.string.field_expense_note)) },
            modifier = Modifier.fillMaxWidth(),
        )
        if (onVoid != null) {
            TextButton(onClick = onVoid) {
                Text(stringResource(R.string.action_void_expense), color = GameDeskTokens.colors.danger)
            }
        }
    }
}
