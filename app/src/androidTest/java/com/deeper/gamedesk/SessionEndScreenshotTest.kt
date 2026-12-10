package com.deeper.gamedesk

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.StationDraft
import java.io.File
import java.util.regex.Pattern
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Visual evidence for the planned-session end (A4), on a real emulator.
 *
 * A real 60-second planned session is started through the real container, then
 * the test waits for the planned-end alert ("انتهى الوقت"), opens the Extend
 * dialog and checks the +30 min / +1 h / custom options.
 *
 * Evidence first: every screenshot and the notes file are written BEFORE the
 * assertion that could fail on that screen, so a failing run still leaves the
 * evidence on disk for `adb pull`. Files go to the app's external files dir
 * (`context.getExternalFilesDir(null)`, pulled from
 * /sdcard/Android/data/com.deeper.gamedesk/files/ by the workflow):
 *
 * - 01-session-at-planned-end.png — the station card at the planned end.
 * - 02-extend-dialog.png — the Extend dialog with its choices.
 * - 03-notes.txt — what the test saw (time-up label, visible card text,
 *   whether the Extend control was found and by which selector, dialog
 *   choices), written before the first assertion and again at the end.
 * - 04-window-hierarchy.xml — the full UiAutomator hierarchy at the planned
 *   end, so a missing control can be diagnosed from what was actually there.
 *
 * The Extend control is matched by its exact text ("تمديد") — the button the
 * card renders for any planned session (HomeScreen.kt, StationCardView: the
 * button exists exactly when session != null && plannedMillis != null). The
 * card is tall and the button sits at its bottom, so if it is below the fold
 * on a small emulator screen the test scrolls the list and looks again — the
 * same interaction a user would do. The control must still be found and
 * tapped; scrolling is not a weaker assertion. Before looking for it, the
 * test asserts on the seeded state itself: the started session must carry
 * plannedMillis = 60_000, otherwise the button cannot render and the failure
 * is in the seed, not in the card.
 */
@RunWith(AndroidJUnit4::class)
class SessionEndScreenshotTest {

    private val device: UiDevice =
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun <T> Outcome<T>.value(): T {
        assertTrue("expected Ok but was $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }

    /** Writes the current screen to [dir]/[name]. Synchronous: the file is closed on return. */
    private fun screenshot(dir: File, name: String, notes: StringBuilder): Boolean {
        val file = File(dir, name)
        val ok = device.takeScreenshot(file)
        val written = ok && file.exists() && file.length() > 0
        notes.append("$name: ${if (written) "written, ${file.length()} bytes" else "FAILED to write"}\n")
        return written
    }

    /** Every non-empty text currently on screen, one per line. */
    private fun visibleText(): String {
        return try {
            device.findObjects(By.text(Pattern.compile(".+")))
                .mapNotNull { it.text }
                .distinct()
                .joinToString("\n")
        } catch (e: Exception) {
            "could not read screen text: $e"
        }
    }

    /** The Extend control, by its exact text. */
    private fun findExtend(): UiObject2? = device.findObject(By.text("تمديد"))

    @Test
    fun sessionScreenAtPlannedEndShowsAlertAndExtendOptions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = (context.applicationContext as GameDeskApp).container
        val stationId = runBlocking {
            container.stations.add(
                StationDraft(1, "PS5-1", StationType.PS5, 3_000L, null, null, StationStatus.AVAILABLE),
            ).value()
        }
        val dir = InstrumentationRegistry.getInstrumentation().targetContext
            .getExternalFilesDir(null)!!.apply { mkdirs() }
        val notes = StringBuilder()

        ActivityScenario.launch(MainActivity::class.java).use {
            val sessionId = runBlocking {
                container.sessions.start(stationId, "أحمد", plannedMillis = 60_000L).value()
            }

            // Screenshots come first: wait for the planned end (a poll — it
            // returns a Boolean and never throws), then write 01 before any
            // assertion or UI lookup that can throw.
            val timeUpSeen = device.wait(Until.hasObject(By.text("انتهى الوقت")), 100_000)
            device.waitForIdle()
            screenshot(dir, "01-session-at-planned-end.png", notes)

            // Assert on the seeded state before looking for the button: the card
            // renders Extend exactly when the session has a planned end, so a
            // seed without one would fail here, not at the button.
            val seeded = runBlocking {
                container.sessions.observeOpen().first().singleOrNull { it.id == sessionId }
            }
            assertNotNull("seeded session missing from open sessions", seeded)
            assertTrue(
                "seeded session has no planned end (button cannot render)",
                seeded!!.plannedMillis == 60_000L,
            )

            val hierarchyFile = File(dir, "04-window-hierarchy.xml")
            try {
                device.dumpWindowHierarchy(hierarchyFile)
            } catch (e: Exception) {
                notes.append("04-window-hierarchy.xml: FAILED ($e)\n")
            }
            if (hierarchyFile.exists()) {
                notes.append("04-window-hierarchy.xml: written, ${hierarchyFile.length()} bytes\n")
            }
            notes.append("time-up label seen: $timeUpSeen\n")
            notes.append("visible text on screen:\n${visibleText()}\n")

            // Look for the Extend control; scroll the list and look again, up to
            // three times, because the button sits at the bottom of a tall card.
            var extend: UiObject2? = null
            for (attempt in 0 until 3) {
                extend = findExtend()
                if (extend != null) break
                if (attempt < 2) {
                    device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 1.0f)
                    device.waitForIdle()
                }
            }
            notes.append("extend control found: ${extend != null} (by text \"تمديد\")\n")
            File(dir, "03-notes.txt").writeText(notes.toString())

            assertTrue("time-up alert never appeared", timeUpSeen)
            assertNotNull("Extend button not found on the card", extend)
            extend!!.click()

            assertTrue(
                "extend dialog never opened",
                device.wait(Until.hasObject(By.text("تمديد الجلسة على PS5-1")), 10_000),
            )
            device.waitForIdle()
            screenshot(dir, "02-extend-dialog.png", notes)
            val choice30 = device.findObject(By.text("30 دقيقة")) != null
            val choice60 = device.findObject(By.text("ساعة")) != null
            val customField = device.findObject(By.text("أو اكتب عدد الدقائق")) != null
            notes.append("dialog choices: 30min=$choice30, 1h=$choice60, custom=$customField\n")
            File(dir, "03-notes.txt").writeText(notes.toString())

            assertTrue("30-minute choice missing", choice30)
            assertTrue("1-hour choice missing", choice60)
            assertTrue("custom-minutes field missing", customField)
        }
    }
}
