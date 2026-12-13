package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.Payment
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Sale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The dashboard's "latest payments" list: newest first, voided money left out, capped. */
@RunWith(RobolectricTestRunner::class)
class RecentPaymentsTest {
    private lateinit var db: GameDeskDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, GameDeskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun newestFirstWithoutVoidedAndLimited(): Unit = runBlocking<Unit> {
        val saleId = db.saleDao().insert(Sale(createdAtWall = 1, customerName = "منى", totalMinor = 900))
        fun payment(amount: Long, at: Long, voided: Long? = null) = Payment(
            saleId = saleId,
            amountMinor = amount,
            method = PaymentMethod.CASH,
            paidAtWall = at,
            idempotencyKey = "k$at",
            voidedAtWall = voided,
        )
        db.paymentDao().insertIgnore(payment(100, 10))
        db.paymentDao().insertIgnore(payment(200, 30))
        db.paymentDao().insertIgnore(payment(300, 20))
        db.paymentDao().insertIgnore(payment(400, 40, voided = 41))

        val recent = db.reportDao().recentPayments(2)

        assertEquals(listOf(200L, 300L), recent.map { it.amountMinor })
        assertEquals("منى", recent.first().customerName)
        assertEquals(null, recent.first().stationName)
    }
}
