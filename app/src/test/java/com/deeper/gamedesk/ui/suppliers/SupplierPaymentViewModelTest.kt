package com.deeper.gamedesk.ui.suppliers

import android.content.Context
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.PurchaseDraft
import com.deeper.gamedesk.data.repo.PurchaseLineInput
import com.deeper.gamedesk.data.repo.SupplierDraft
import com.deeper.gamedesk.ui.common.UiMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The payment ViewModel's busy guard: two rapid confirms record one payment, and
 * validation errors surface as messages instead of opening the confirm dialog.
 * Real [AppContainer] (file database), the same harness as [ReportsViewModelTest]:
 * the ViewModel's scope runs on the main looper, which Robolectric pauses, so
 * [waitUntil] pumps it while waiting.
 */
@RunWith(RobolectricTestRunner::class)
class SupplierPaymentViewModelTest {

    private lateinit var context: Context
    private lateinit var container: AppContainer
    private lateinit var viewModel: SupplierPaymentViewModel
    private lateinit var messages: MutableList<UiMessage>
    private lateinit var collectScope: CoroutineScope
    private lateinit var collectJob: Job

    private var supplierId: Long = 0
    private var purchaseId: Long = 0

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(GameDeskDatabase.FILE_NAME)
        container = AppContainer(context)
        supplierId = (container.suppliers.add(SupplierDraft("المورد الأول", null, null, null)) as Outcome.Ok).value
        val productId = container.database.productDao().insert(
            Product(name = "بيبسي", category = "مشروبات", priceMinor = 1_000),
        )
        purchaseId = (container.suppliers.createPurchase(
            PurchaseDraft(
                supplierId,
                listOf(PurchaseLineInput(productId, 5, 2_000)),
                paidMinor = 0,
                paidMethod = null,
                notes = null,
            ),
        ) as Outcome.Ok).value
        viewModel = SupplierPaymentViewModel(container, supplierId, purchaseId)
        messages = mutableListOf()
        collectScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        collectJob = collectScope.launch { viewModel.messagesFlow.collect { messages.add(it) } }
        // uiState is WhileSubscribed: without a collector it never loads and
        // requestSave sees the empty initial state (no supplier, no balance).
        collectScope.launch { viewModel.uiState.collect { } }
        waitUntil { viewModel.uiState.value.loaded }
    }

    @After
    fun tearDown() {
        if (::collectJob.isInitialized) collectJob.cancel()
        if (::collectScope.isInitialized) collectScope.cancel()
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        if (::container.isInitialized) container.database.close()
        if (::context.isInitialized) context.deleteDatabase(GameDeskDatabase.FILE_NAME)
    }

    private suspend fun waitUntil(timeoutMs: Long = 10_000, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (check()) return
            delay(50)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun confirm_twiceRapidly_recordsExactlyOnePayment() = runBlocking {
        // The amount field is EGP text: "10" is 1,000 piastres of the 10,000 owed.
        viewModel.amountText.value = "10"
        viewModel.setMethod(PaymentMethod.CASH)
        viewModel.requestSave()
        assertTrue(viewModel.showConfirm.value)

        var saved = 0
        viewModel.confirm { saved++ }
        viewModel.confirm { saved++ }
        waitUntil { saved == 1 }
        // One more pump: a second confirm that was not dropped by the guard would run now.
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, saved)
        val payments = container.suppliers.observePayments(supplierId).first()
        assertEquals(1, payments.size)
        assertEquals(1_000L, payments.single().amount)
        assertEquals(9_000L, container.suppliers.purchaseRemaining(purchaseId))
    }

    @Test
    fun requestSave_amountOverTheRemainingShowsAnErrorAndNoConfirmDialog() = runBlocking {
        // 100.01 EGP is 10,001 piastres: one piastre over the 10,000 remaining.
        viewModel.amountText.value = "100.01"
        viewModel.setMethod(PaymentMethod.CASH)
        viewModel.requestSave()
        waitUntil { messages.isNotEmpty() }
        assertEquals(R.string.err_payment_exceeds_balance, messages.single().resId)
        assertEquals(false, viewModel.showConfirm.value)
    }

    @Test
    fun requestSave_noMethodChosenShowsAnError() = runBlocking {
        viewModel.amountText.value = "10"
        viewModel.requestSave()
        waitUntil { messages.isNotEmpty() }
        assertEquals(R.string.err_payment_no_method, messages.single().resId)
        assertEquals(false, viewModel.showConfirm.value)
    }

    @Test
    fun requestSave_zeroAmountShowsAnError() = runBlocking {
        viewModel.amountText.value = "0"
        viewModel.setMethod(PaymentMethod.CASH)
        viewModel.requestSave()
        waitUntil { messages.isNotEmpty() }
        assertEquals(R.string.err_payment_amount, messages.single().resId)
        assertEquals(false, viewModel.showConfirm.value)
    }
}
