package com.deeper.gamedesk

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.StationDraft
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Visual evidence for the planned-session end (A4), on a real emulator.
 *
 * Starts a 60-second planned session on a fresh install (no PIN is set yet, so
 * the home screen opens directly), waits for real time to reach the planned end,
 * and screenshots the session screen twice: once with the time-up alert and the
 * Extend button on the card, once with the extend dialog open showing the +30
 * minutes / +1 hour / custom choices. Screenshots land in the app's external
 * files dir so the workflow can pull them with adb and upload them as an
 * artifact. The assertions fail loudly if the alert or any of the three choices
 * is missing; the screenshots are the visual proof.
 *
 * Needs: androidTestImplementation androidx.test.uiautomator, androidx.test.ext
 * junit, androidx.test.core (see the screenshot workflow file).
 */
@RunWith(AndroidJUnit4::class)
class SessionEndScreenshotTest {

    private val device: UiDevice =
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun <T> Outcome<T>.value(): T {
        assertTrue("expected Ok but was $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }

    @Test
    fun sessionScreenAtPlannedEndShowsAlertAndExtendOptions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = (context.applicationContext as GameDeskApp).container
        val stationId = runBlocking {
            container.stations.add(
                StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE),
            ).value()
        }

        ActivityScenario.launch(MainActivity::class.java).use {
            runBlocking {
                container.sessions.start(stationId, "أحمد", plannedMillis = 60_000L).value()
            }

            // The planned end is 60 seconds after the start. The screen ticker
            // auto-stops the session there and the card shows "انتهى الوقت".
            assertTrue(
                "time-up alert never appeared",
                device.wait(Until.hasObject(By.text("انتهى الوقت")), 100_000),
            )
            device.waitForIdle()

            val dir = InstrumentationRegistry.getInstrumentation().targetContext
                .getExternalFilesDir(null)!!.apply { mkdirs() }
            assertTrue(
                "first screenshot failed",
                device.takeScreenshot(File(dir, "01-session-at-planned-end.png")),
            )

            // Open the extend dialog from the card's Extend button.
            val extendButton = device.findObject(By.text("تمديد"))
            assertNotNull("Extend button not found on the card", extendButton)
            extendButton.click()
            assertTrue(
                "extend dialog never opened",
                device.wait(Until.hasObject(By.text("تمديد الجلسة على PS5-1")), 10_000),
            )
            assertNotNull("30-minute choice missing", device.findObject(By.text("30 دقيقة")))
            assertNotNull("1-hour choice missing", device.findObject(By.text("ساعة")))
            assertNotNull(
                "custom-minutes field missing",
                device.findObject(By.text("أو اكتب عدد الدقائق")),
            )
            device.waitForIdle()
            assertTrue(
                "second screenshot failed",
                device.takeScreenshot(File(dir, "02-extend-dialog.png")),
            )
        }
    }
}
