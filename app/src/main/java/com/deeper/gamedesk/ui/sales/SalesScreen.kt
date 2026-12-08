package com.deeper.gamedesk.ui.sales

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.ChoiceRow
import com.deeper.gamedesk.ui.expenses.ExpensesScreen
import com.deeper.gamedesk.ui.products.ProductsScreen
import com.deeper.gamedesk.ui.theme.Spacing

private enum class SalesSection { PRODUCTS, EXPENSES }

/** The "Sales" tab: the product list and the shop expenses, one switch apart. */
@Composable
fun SalesScreen() {
    var section by rememberSaveable { mutableStateOf(SalesSection.PRODUCTS) }
    Column(modifier = Modifier.fillMaxSize()) {
        ChoiceRow(
            options = SalesSection.entries,
            selected = section,
            label = {
                stringResource(
                    if (it == SalesSection.PRODUCTS) R.string.sales_section_products else R.string.sales_section_expenses,
                )
            },
            onSelect = { section = it },
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md),
        )
        Box(modifier = Modifier.weight(1f)) {
            when (section) {
                SalesSection.PRODUCTS -> ProductsScreen()
                SalesSection.EXPENSES -> ExpensesScreen()
            }
        }
    }
}
