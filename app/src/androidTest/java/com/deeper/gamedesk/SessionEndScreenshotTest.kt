package com.deeper.gamedesk

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.StationDraft
import java.io.File
import java.util.regex.Pattern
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
 * The Extend control is matched by its testTag ("extend_session", set on the
 * card's Extend button in HomeScreen.kt) first, then by its text ("تمديد").
 * The card is tall and the button sits at its bottom, so if it is below the
 * fold on a small emulator screen the test scrolls the list and looks again —
 * the same interaction a user would do. The control must still be found and
 * tapped; scrolling is not a weaker assertion.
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

    /** The Extend control, by its testTag first, then by its text. Returns which matched. */
    private fun findExtend(): Pair<UiObject2?, String> {
        val byTag = device.findObject(By.res("com.deeper.gamedesk:id/extend_session"))
        if (byTag != null) return byTag to "testTag"
        val byText = device.findObject(By.text("تمديد"))
        if (byText != null) return byText to "text"
        return null to "neither"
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
        val dir = InstrumentationRegistry.getInstrumentation().targetContext
            .getExternalFilesDir(null)!!.apply { mkdirs() }
        val notes = StringBuilder()

        ActivityScenario.launch(MainActivity::class.java).use {
            runBlocking {
                container.sessions.start(stationId, "أحمد", plannedMillis = 60_000L).value()
            }

            // Wait for the planned end, then capture the evidence BEFORE asserting
            // anything about it.
            val timeUpSeen = device.wait(Until.hasObject(By.text("انتهى الوقت")), 100_000)
            device.waitForIdle()
            screenshot(dir, "01-session-at-planned-end.png", notes)
            val hierarchyOk = try {
                device.dumpWindowHierarchy(File(dir, "04-window-hierarchy.xml"))
            } catch (e: Exception) {
                notes.append("04-window-hierarchy.xml: FAILED ($e)\n")
                false
            }
            if (hierarchyOk) notes.append("04-window-hierarchy.xml: written\n")
            notes.append("time-up label seen: $timeUpSeen\n")
            notes.append("visible text on screen:\n${visibleText()}\n")

            // Look for the Extend control; scroll the list and look again, up to
            // three times, because the button sits at the bottom of a tall card.
            var extend: UiObject2? = null
            var foundBy = "neither"
            for (attempt in 0 until 3) {
                val (found, by) = findExtend()
                if (found != null) {
                    extend = found
                    foundBy = by
                    break
                }
                if (attempt < 2) {
                    device.findObject(By.scrollable(true))?.scrollForward()
                    device.waitForIdle()
                }
            }
            notes.append("extend control found: ${extend != null} (by $foundBy)\n")
            File(dir, "03-notes.txt").writeText(notes.toString())

            assertTrue("time-up alert never appeared", timeUpSeen)
            assertNotNull("Extend button not found on the card", extend)
            assertTrue("Extend button would not tap", extend!!.click())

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
