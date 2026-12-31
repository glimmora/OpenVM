package com.openvm

import android.app.Activity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Checklist state transitions driven by install progress messages
 * ([SetupChecklistSupport.updateChecklist]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SetupChecklistTransitionsTest {

    private class Checklist(activity: Activity) {
        val container: LinearLayout = LinearLayout(activity)
        val steps = List(6) { index ->
            TextView(activity).apply {
                text = "[ ] Step ${index + 1}"
                tag = "step${index + 1}"
            }
        }

        fun update(msg: String) = SetupChecklistSupport.updateChecklist(
            checklistContainer = container,
            step1 = steps[0],
            step2 = steps[1],
            step3 = steps[2],
            step4 = steps[3],
            step5 = steps[4],
            step6 = steps[5],
            msg = msg
        )

        fun doneCount(): Int = steps.count { it.text.toString().startsWith("[✓]") }
        fun activeTag(): String? =
            steps.firstOrNull { it.currentTextColor == 0xFF00E5FF.toInt() }?.tag as? String
    }

    private fun checklist(): Checklist {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return Checklist(activity)
    }

    @Test
    fun updateMakesChecklistContainerVisible() {
        val c = checklist()
        c.container.visibility = View.GONE
        c.update("Starting setup...")
        assertEquals(View.VISIBLE, c.container.visibility)
    }

    @Test
    fun downloadingCompletesStep1AndActivatesStep2() {
        val c = checklist()
        c.update("Downloading container image v1.0.0...")
        assertEquals(1, c.doneCount())
        assertTrue(c.steps[0].text.toString().startsWith("[✓]"))
        assertEquals("step2", c.activeTag())
    }

    @Test
    fun extractingCompletesFirstTwoSteps() {
        val c = checklist()
        c.update("Extracting rootfs (this may take a while)...")
        assertEquals(2, c.doneCount())
        assertEquals("step3", c.activeTag())
    }

    @Test
    fun nativeSetupCompletesThreeSteps() {
        val c = checklist()
        c.update("Executing native setup script...")
        assertEquals(3, c.doneCount())
        assertEquals("step4", c.activeTag())
        c.update("Configuring DNS...")
        assertEquals("step4", c.activeTag())
    }

    @Test
    fun installingSoftwareCompletesFourSteps() {
        val c = checklist()
        c.update("Installing optional software...")
        assertEquals(4, c.doneCount())
        assertEquals("step5", c.activeTag())
    }

    @Test
    fun installationCompleteChecksEveryStep() {
        val c = checklist()
        c.update("installation complete")
        assertEquals(6, c.doneCount())
        assertNull(c.activeTag())
    }

    @Test
    fun successAndReadyAlsoCompleteEverything() {
        val c = checklist()
        c.update("System ready")
        assertEquals(6, c.doneCount())
    }

    @Test
    fun outOfOrderDownloadMessageReopensStep2() {
        // Late "downloading" tick after "extracting": step2 goes back to
        // pending ([ ]) while step1 stays completed — documented behavior.
        val c = checklist()
        c.update("Extracting rootfs...")
        assertEquals(2, c.doneCount())
        c.update("downloading: retried chunk")
        assertEquals(1, c.doneCount())
        assertEquals("step2", c.activeTag())
        assertTrue(c.steps[1].text.toString().startsWith("[ ]"))
    }

    @Test
    fun unrelatedMessagesLeaveChecklistUntouched() {
        val c = checklist()
        c.update("Get:1 http://deb.debian.org/debian trixie/main arm64")
        assertEquals(0, c.doneCount())
        assertNull(c.activeTag())
    }
}
