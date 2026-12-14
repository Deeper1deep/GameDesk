package com.deeper.gamedesk.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.ui.customers.CustomerEditDialog
import com.deeper.gamedesk.ui.home.DayOpeningDialog
import com.deeper.gamedesk.ui.products.ProductEditDialog
import com.deeper.gamedesk.ui.products.StockDialog
import com.deeper.gamedesk.ui.session.ExtendSessionDialog
import com.deeper.gamedesk.ui.session.SessionItemsDialog
import com.deeper.gamedesk.ui.session.StartSessionDialog
import com.deeper.gamedesk.ui.suppliers.PurchaseItemDialog
import com.deeper.gamedesk.ui.suppliers.SupplierEditDialog
import com.deeper.gamedesk.ui.theme.GameDeskTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Opens the form sheets and checks each one draws its action button. A sheet scrolls its own
 * content, so a form that brought a second scroller with it would crash here, not on the counter.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SheetsRenderTest {

    @get:Rule
    val compose = createComposeRule()

    private val product = Product(id = 1, name = "مياه", category = "مشروبات", priceMinor = 1_000, stockQty = 4, lowStockThreshold = 1)

    private fun opens(label: String, sheet: @Composable () -> Unit) {
        compose.setContent { GameDeskTheme { sheet() } }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun startSession() = opens("بدء اللعب") { StartSessionDialog("جهاز 1", emptyList(), { _, _, _ -> }, {}) }
    @Test fun extendSession() = opens("إلغاء") { ExtendSessionDialog("جهاز 1", 3_600_000, 60_000, {}, {}) }
    @Test fun sessionItems() = opens("مياه") { SessionItemsDialog("جهاز 1", "ج.م", listOf(product), emptyList(), {}, null, {}) }
    @Test fun customer() = opens("إلغاء") { CustomerEditDialog(null, {}, null, {}) }
    @Test fun productForm() = opens("إلغاء") { ProductEditDialog(null, {}, null, {}) }
    @Test fun stock() = opens("إلغاء") { StockDialog(product, { _, _ -> }, {}) }
    @Test fun dayOpening() = opens("إلغاء") { DayOpeningDialog("ج.م", null, {}, {}) }
    @Test fun supplier() = opens("إلغاء") { SupplierEditDialog(null, {}, null, {}) }
    @Test fun purchaseLine() = opens("إلغاء") { PurchaseItemDialog(listOf(product), { _, _, _ -> }, {}) }
}
