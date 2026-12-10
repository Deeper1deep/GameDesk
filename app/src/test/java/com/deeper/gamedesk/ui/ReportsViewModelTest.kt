package com.deeper.gamedesk.ui

import android.content.Context
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.ProductDraft
import com.deeper.gamedesk.data.repo.SaleLine
import com.deeper.gamedesk.ui.reports.ReportsUiState
import com.deeper.gamedesk.ui.reports.ReportsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
 * The Reports screen reads through a real [AppContainer] (file database, real clock), so the
 * sale below lands in today's period. The ViewModel's scope runs on the main looper, which
 * Robolectric pauses: [waitUntil] pumps it while waiting, and never uses a real 5-second
 * delay — there is no periodic ticker left to wait on.
 */
@RunWith(RobolectricTestRunner::class)
class ReportsViewModelTest {

    private lateinit var context: Context
    private lateinit var container: AppContainer
    private lateinit var viewModel: ReportsViewModel
    private lateinit var states: MutableList<ReportsUiState>
    private lateinit var collectScope: CoroutineScope
    private lateinit var collectJob: Job

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(GameDeskDatabase.FILE_NAME)
        container = AppContainer(context)
        viewModel = ReportsViewModel(container)
        states = mutableListOf()
    }

    @After
    fun tearDown() {
        if (::collectJob.isInitialized) collectJob.cancel()
        if (::collectScope.isInitialized) collectScope.cancel()
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        if (::container.isInitialized) container.database.close()
        if (::context.isInitialized) context.deleteDatabase(GameDeskDatabase.FILE_NAME)
    }

    private fun <T> Outcome<T>.value(): T {
        assertTrue("expected Ok but was $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }

    /** Collects state on its own scope: the collector must outlive the runBlocking test body. */
    private fun startCollecting() {
        collectScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        collectJob = collectScope.launch { viewModel.state.collect { states.add(it) } }
    }

    /**
     * Runs pending main-looper work (the ViewModel's scope lives there) until [check] holds
     * or [timeoutMs] passes. The looper pump is what lets Room's invalidation flow and the
     * re-read reach the state; the delay only yields the test thread between pumps.
     */
    private suspend fun waitUntil(timeoutMs: Long = 10_000, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (check()) return
            delay(50)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("condition not met within ${timeoutMs}ms; last state: ${states.lastOrNull()}", check())
    }

    /** Pumps the main looper for [ms] without expecting any new state. */
    private suspend fun idleFor(ms: Long) {
        val deadline = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(50)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun latestLoaded(): ReportsUiState? = states.lastOrNull()?.takeIf { it.loaded }

    @Test
    fun stateUpdatesWhenAPaymentIsRecorded() = runBlocking {
        startCollecting()
        waitUntil { latestLoaded() != null }

        // A stand-alone sale with no payment: 10.00 charged, 10.00 still owed, nothing collected.
        val product = container.products.add(ProductDraft("بيبسي", "مشروبات", 1_000L, null, 20, 0, true)).value()
        val sale = container.sales.sell(listOf(SaleLine(product, 1)), null).value()
        waitUntil {
            latestLoaded()?.report?.let { it.totalSales.minor == 1_000L && it.outstanding.minor == 1_000L } == true
        }

        // Settling the debt: the report follows the payment, with no manual refresh.
        container.sales.paySale(sale.saleId, Money(1_000), PaymentMethod.CASH, null, "vm-pay-1").value()
        waitUntil {
            latestLoaded()?.report?.let { it.collected.minor == 1_000L && it.outstanding.minor == 0L } == true
        }
        val report = latestLoaded()!!.report!!
        assertEquals(1_000L, report.totalSales.minor)
        assertEquals(1_000L, report.collected.minor)
        assertEquals(0L, report.outstanding.minor)
    }

    @Test
    fun stateDoesNotReEmitWithoutChanges() = runBlocking {
        startCollecting()
        waitUntil { latestLoaded() != null }
        val countAfterLoad = states.size
        // Nothing writes, so nothing may re-emit. Three seconds of pumping the looper is
        // long enough for any stray periodic re-read to show up as a new state.
        idleFor(3_000)
        assertEquals(countAfterLoad, states.size)
    }
}
