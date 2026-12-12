package com.deeper.gamedesk.ui.sales

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.CenteredContent
import com.deeper.gamedesk.ui.common.ChipOption
import com.deeper.gamedesk.ui.common.EmptyState
import com.deeper.gamedesk.ui.common.FilterChips
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.LoadingState
import com.deeper.gamedesk.ui.common.SearchField
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.theme.Spacing
import kotlinx.coroutines.delay

// Product cards never get narrower than this: two across on a phone, more on a tablet.
private val ProductCardMinWidth = Spacing.xxl * 5

// Room under the last product for the cart bar and the bottom navigation bar.
private val BottomClearance = Spacing.xxl * 4

/**
 * Direct sale: a customer buys products without a play session and without a station. The screen
 * only picks products and shows numbers; stock, discount and payment rules are PosLogic's and
 * SalesRepository.sell()'s, reached through [PosViewModel]. [onOpenProducts] is the action of the
 * "no products yet" state: it switches the Sales tab to its products section.
 */
@Composable
fun PosScreen(
    onOpenProducts: () -> Unit,
    viewModel: PosViewModel = appViewModel { PosViewModel(it) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val completed by viewModel.completed.collectAsStateWithLifecycle()

    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var showCart by rememberSaveable { mutableStateOf(false) }
    var showPayment by rememberSaveable { mutableStateOf(false) }
    var discountText by rememberSaveable { mutableStateOf("") }

    // The products come from the local database in a blink, but the first emission is an empty
    // placeholder: until a moment has passed an empty list shows a loading state.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(700)
        settled = true
    }

    val symbol = state.currencySymbol.ifBlank { stringResource(R.string.default_currency_symbol) }
    val receiptShopName = state.shopName.ifBlank { stringResource(R.string.app_name) }
    val lines = remember(state.products, state.cart) { cartLines(state.products, state.cart) }
    val subtotal = lines.subtotal()
    val categories = remember(state.products) { state.products.categoriesForSale() }
    val activeCategory = category?.takeIf { it in categories }
    val visible = remember(state.products, query, activeCategory) { state.products.forSale(query, activeCategory) }
    val cartQuote = quoteCheckout(subtotal, discountText, PaymentPlan.FULL, "", state.canDiscount)

    // A confirmed sale closes the cart and the payment step and starts the next sale clean.
    LaunchedEffect(completed) {
        if (completed != null) {
            showCart = false
            showPayment = false
            discountText = ""
        }
    }
    // Nothing left to sell: close the steps that need a cart.
    LaunchedEffect(lines.isEmpty()) {
        if (lines.isEmpty()) {
            showCart = false
            showPayment = false
        }
    }

    CenteredContent {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = ProductCardMinWidth),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = Spacing.lg,
                    end = Spacing.lg,
                    top = Spacing.sm,
                    bottom = BottomClearance,
                ),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                if (state.products.isEmpty()) {
                    item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                        if (!settled) {
                            LoadingState()
                        } else {
                            EmptyState(
                                icon = Icons.Rounded.ShoppingCart,
                                title = stringResource(R.string.pos_empty_title),
                                message = stringResource(R.string.pos_empty_message),
                                actionLabel = stringResource(R.string.pos_empty_action),
                                onAction = onOpenProducts,
                            )
                        }
                    }
                } else {
                    item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
                        SearchField(
                            query = query,
                            onQueryChange = { query = it },
                            placeholder = stringResource(R.string.pos_search_hint),
                        )
                    }
                    if (categories.size > 1) {
                        item(key = "categories", span = { GridItemSpan(maxLineSpan) }) {
                            val options = buildList<ChipOption<String?>> {
                                add(ChipOption(null, stringResource(R.string.home_filter_all)))
                                categories.forEach { add(ChipOption(it, it)) }
                            }
                            FilterChips(options = options, selected = activeCategory, onSelect = { category = it })
                        }
                    }
                    if (lines.isEmpty()) {
                        item(key = "hint", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                text = stringResource(R.string.pos_hint_tap),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (visible.isEmpty()) {
                        item(key = "no-results", span = { GridItemSpan(maxLineSpan) }) {
                            EmptyState(
                                icon = Icons.Rounded.Search,
                                title = stringResource(R.string.pos_no_results_title),
                                message = stringResource(R.string.pos_no_results_message),
                                actionLabel = stringResource(R.string.pos_clear_filters),
                                onAction = {
                                    query = ""
                                    category = null
                                },
                            )
                        }
                    } else {
                        items(visible, key = { it.id }) { product ->
                            PosProductCard(
                                product = product,
                                inCart = state.cart[product.id] ?: 0,
                                symbol = symbol,
                                onAdd = { viewModel.add(product) },
                            )
                        }
                    }
                }
            }
            if (lines.isNotEmpty()) {
                PosCartBar(
                    itemCount = lines.itemCount(),
                    subtotalText = Formatting.moneyWithSymbol(subtotal, symbol),
                    onOpen = { showCart = true },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(Spacing.lg),
                )
            }
        }
    }

    if (showCart) {
        PosCartSheet(
            lines = lines,
            symbol = symbol,
            canDiscount = state.canDiscount,
            discountText = discountText,
            onDiscountChange = { discountText = it },
            quote = cartQuote,
            onQuantity = { product, quantity -> viewModel.setQuantity(product, quantity) },
            onRemove = { productId -> viewModel.remove(productId) },
            onClear = {
                viewModel.clearCart()
                discountText = ""
            },
            onContinue = {
                viewModel.clearError()
                showCart = false
                showPayment = true
            },
            onDismiss = { showCart = false },
        )
    }

    if (showPayment) {
        PosPaymentSheet(
            lines = lines,
            state = state,
            discountText = discountText,
            errorRes = error,
            onConfirm = { request -> viewModel.checkout(request, receiptShopName) },
            onDismiss = {
                showPayment = false
                showCart = true
            },
        )
    }

    completed?.let { done ->
        PosReceiptSheet(done = done, symbol = symbol, onDismiss = { viewModel.dismissCompleted() })
    }
}
