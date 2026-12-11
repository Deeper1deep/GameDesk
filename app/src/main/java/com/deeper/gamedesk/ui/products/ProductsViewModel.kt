package com.deeper.gamedesk.ui.products

import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.ui.common.ActionViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class ProductsUiState(
    val products: List<Product> = emptyList(),
    val currencySymbol: String = "",
    /** Presentation gate; ProductRepository enforces MANAGE_PRODUCTS. */
    val canManage: Boolean = true,
)

class ProductsViewModel(private val container: AppContainer) : ActionViewModel() {

    val state: StateFlow<ProductsUiState> = combine(
        container.products.observeAll(),
        container.settings.observe(),
        container.auth.state,
    ) { products, settings, auth ->
        ProductsUiState(
            products = products,
            currencySymbol = settings.currencySymbol,
            canManage = auth.can(AppPermission.MANAGE_PRODUCTS),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProductsUiState())

    fun add(draft: ProductDraft, onSaved: () -> Unit) = guarded {
        handle(container.products.add(draft), onSaved)
    }

    fun update(id: Long, draft: ProductDraft, onSaved: () -> Unit) = guarded {
        handle(container.products.update(id, draft), onSaved)
    }

    fun setActive(id: Long, active: Boolean, onDone: () -> Unit) = guarded {
        handle(container.products.setActive(id, active), onDone)
    }

    fun adjustStock(id: Long, delta: Int, note: String, onDone: () -> Unit) = guarded {
        handle(container.products.adjustStock(id, delta, note.ifBlank { null }), onDone)
    }
}
