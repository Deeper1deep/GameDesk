package com.deeper.gamedesk.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.enabledMethods
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {

    private lateinit var db: GameDeskDatabase
    private lateinit var settings: SettingsRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, GameDeskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settings = SettingsRepository(db.settingsDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun defaultsApplyUntilSomethingIsSaved() = runBlocking {
        val current = settings.observe().first()
        assertEquals(ShopSettings(), current)
        assertEquals(PaymentMethod.entries, current.enabledMethods())
    }

    @Test
    fun savedSettingsRoundTrip() = runBlocking {
        settings.save(
            ShopSettings(
                shopName = "جيم ديسك",
                currencySymbol = "ج",
                roundingPolicy = RoundingPolicy.UP_30_MIN,
                minimumChargeMinor = 1_000,
                defaultHourlyRateMinor = 3_000,
                darkTheme = false,
            ),
        )
        val current = settings.current()
        assertEquals("جيم ديسك", current.shopName)
        assertEquals("ج", current.currencySymbol)
        assertEquals(RoundingPolicy.UP_30_MIN, current.roundingPolicy)
        assertEquals(1_000L, current.minimumChargeMinor)
        assertEquals(3_000L, current.defaultHourlyRateMinor)
        assertFalse(current.darkTheme)
    }

    @Test
    fun enabledMethodsRoundTripAndNeverEmpty() = runBlocking {
        val outcome = settings.saveEnabledMethods(listOf(PaymentMethod.CASH, PaymentMethod.WALLET))
        assertTrue(outcome is Outcome.Ok)
        assertEquals(listOf(PaymentMethod.CASH, PaymentMethod.WALLET), settings.current().enabledMethods())

        val empty = settings.saveEnabledMethods(emptyList())
        assertTrue(empty is Outcome.Fail)
        assertEquals(FailReason.INVALID_INPUT, (empty as Outcome.Fail).reason)
        // The failed save changed nothing.
        assertEquals(listOf(PaymentMethod.CASH, PaymentMethod.WALLET), settings.current().enabledMethods())
    }

    @Test
    fun pinIsStoredOnlyAsAHashAndVerifies() = runBlocking {
        assertFalse(settings.verifyPin("1234")) // no PIN set yet

        val outcome = settings.setPin("1234")
        assertTrue(outcome is Outcome.Ok)

        val stored = settings.current()
        assertTrue(stored.pinHash != null)
        assertTrue(stored.pinSalt != null)
        assertNotEquals("1234", stored.pinHash) // never plaintext
        assertFalse(stored.pinHash!!.contains("1234"))

        assertTrue(settings.verifyPin("1234"))
        assertFalse(settings.verifyPin("9999"))
    }

    @Test
    fun changingThePinUsesANewSalt() = runBlocking {
        settings.setPin("1234")
        val first = settings.current()
        settings.setPin("5678")
        val second = settings.current()
        assertNotEquals(first.pinSalt, second.pinSalt)
        assertTrue(settings.verifyPin("5678"))
        assertFalse(settings.verifyPin("1234"))
    }

    @Test
    fun clearingThePinNeedsThePin() = runBlocking {
        settings.setPin("1234")
        val wrong = settings.clearPin("0000")
        assertTrue(wrong is Outcome.Fail)
        assertEquals(FailReason.WRONG_PIN, (wrong as Outcome.Fail).reason)
        assertTrue(settings.verifyPin("1234")) // still set

        val ok = settings.clearPin("1234")
        assertTrue(ok is Outcome.Ok)
        assertNull(settings.current().pinHash)
        assertFalse(settings.verifyPin("1234"))
    }

    @Test
    fun aPinMustBeDigits() = runBlocking {
        assertTrue(settings.setPin("12a4") is Outcome.Fail)
        assertTrue(settings.setPin("123") is Outcome.Fail) // too short
        assertNull(settings.current().pinHash)
    }
}
