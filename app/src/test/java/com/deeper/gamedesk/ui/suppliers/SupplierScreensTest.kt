package com.deeper.gamedesk.ui.suppliers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.GameDeskApp
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.data.db.SupplierPayment
import com.deeper.gamedesk.data.db.SupplierPurchase
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The suppliers screens on a real activity: the history list holds purchases and
 * payments (two different id sequences, both starting at 1), and every screen must
 * follow the supplier it was opened with instead of keeping the first one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SupplierScreensTest {

    @get:Rule
    val compose = createComposeRule()

    private val container: AppContainer
        get() = ApplicationProvider.getApplicationContext<GameDeskApp>().container

    private fun insertSupplier(name: String): Long = runBlocking {
        container.database.supplierDao().insert(
            Supplier(name = name, createdAt = 1L, updatedAt = 1L),
        )
    }

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /**
     * One supplier's history holds purchase #1 and payment #1 at the same time, because
     * each table counts from 1. The list keyed both by the raw id and Compose threw
     * "Key 1 was already used", which killed the details screen as soon as a supplier
     * had a purchase and a payment.
     */
    @Test
    fun detailsScreenShowsAPurchaseAndAPaymentThatShareAnId() {
        val supplierId = insertSupplier("مورد الاختبار")
        val purchaseId = runBlocking {
            container.database.supplierPurchaseDao().insert(
                SupplierPurchase(
                    supplierId = supplierId,
                    totalAmount = 10_000,
                    paidAmount = 5_000,
                    purchaseDate = 1L,
                    createdAt = 1L,
                ),
            )
        }
        runBlocking {
            container.database.supplierPaymentDao().insert(
                SupplierPayment(
                    supplierId = supplierId,
                    purchaseId = purchaseId,
                    amount = 5_000,
                    paymentMethod = "CASH",
                    paymentDate = 1L,
                    createdAt = 1L,
                ),
            )
        }

        compose.setContent {
            SupplierDetailsScreen(
                supplierId = supplierId,
                onBack = {},
                onNewPurchase = {},
                onNewPayment = {},
            )
        }

        awaitText("مورد الاختبار")
        compose.onNodeWithText("مورد الاختبار").assertExists()
    }

    /** Opening a second supplier must show the second one, not the first one's data. */
    @Test
    fun detailsScreenFollowsTheSupplierItIsOpenedWith() {
        val first = insertSupplier("مورد الأول")
        val second = insertSupplier("مورد الثاني")
        var supplierId by mutableStateOf(first)

        compose.setContent {
            SupplierDetailsScreen(
                supplierId = supplierId,
                onBack = {},
                onNewPurchase = {},
                onNewPayment = {},
            )
        }
        awaitText("مورد الأول")

        supplierId = second
        awaitText("مورد الثاني")
        compose.onNodeWithText("مورد الثاني").assertExists()
    }

    /** Purchase entry is the write path: it must be bound to the supplier it was opened for. */
    @Test
    fun purchaseEntryIsBoundToTheSupplierItWasOpenedFor() {
        val first = insertSupplier("مورد أ")
        val second = insertSupplier("مورد ب")
        var supplierId by mutableStateOf(first)

        compose.setContent {
            PurchaseEntryScreen(supplierId = supplierId, onBack = {}, onSaved = {})
        }
        awaitText("مورد أ")

        supplierId = second
        awaitText("مورد ب")
        compose.onNodeWithText("مورد ب").assertExists()
    }
}
