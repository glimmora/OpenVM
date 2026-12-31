package com.openvm

import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Hardware-key wiring of the terminal IME host view — the mapping from
 * [KeyEvent]s to PTY payloads (Enter family, Backspace / Delete, arrows with
 * DECSET modes) that [TerminalInputSupport.setupTerminalInput] installs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TerminalImeHardwareKeyTest {

    private class Recorder {
        val commits = mutableListOf<String>()
        var enters = 0
        var backspaces = 0
    }

    private fun down(code: Int): KeyEvent = KeyEvent(KeyEvent.ACTION_DOWN, code)

    private fun up(code: Int): KeyEvent = KeyEvent(KeyEvent.ACTION_UP, code)

    private fun newView(
        rec: Recorder,
        appKeypad: () -> Boolean = { false },
        appCursor: () -> Boolean = { false }
    ): TerminalImeEditText {
        val et = TerminalImeEditText(ApplicationProvider.getApplicationContext())
        et.applicationKeypad = appKeypad
        et.applicationCursorKeys = appCursor
        et.onImeCommit = { rec.commits += it }
        et.onImeEnter = { rec.enters++ }
        et.onImeBackspace = { rec.backspaces++ }
        return et
    }

    @Test
    fun numpadEnterSendsSs3mInApplicationKeypadMode() {
        val rec = Recorder()
        val et = newView(rec, appKeypad = { true })
        assertTrue(et.handleHardwareKey(down(KeyEvent.KEYCODE_NUMPAD_ENTER)))
        assertEquals(listOf("\u001BOM"), rec.commits)
        assertEquals(0, rec.enters)
        assertEquals(0, rec.backspaces)
    }

    @Test
    fun numpadEnterSendsCarriageReturnOutsideApplicationKeypadMode() {
        val rec = Recorder()
        val et = newView(rec, appKeypad = { false })
        assertTrue(et.handleHardwareKey(down(KeyEvent.KEYCODE_NUMPAD_ENTER)))
        assertEquals(1, rec.enters)
        assertTrue(rec.commits.isEmpty())
    }

    @Test
    fun mainEnterAlwaysSendsCarriageReturnEvenInApplicationKeypadMode() {
        val rec = Recorder()
        val et = newView(rec, appKeypad = { true })
        assertTrue(et.handleHardwareKey(down(KeyEvent.KEYCODE_ENTER)))
        assertEquals(1, rec.enters)
        assertTrue(rec.commits.isEmpty())
    }

    @Test
    fun hardwareBackspaceAndForwardDelete() {
        val rec = Recorder()
        val et = newView(rec)
        assertTrue(et.handleHardwareKey(down(KeyEvent.KEYCODE_DEL)))
        assertEquals(1, rec.backspaces)
        assertTrue(rec.commits.isEmpty())

        // Forward delete is CSI 3~ (delete-under-cursor), not backspace.
        assertTrue(et.handleHardwareKey(down(KeyEvent.KEYCODE_FORWARD_DEL)))
        assertEquals(listOf("\u001B[3~"), rec.commits)
        assertEquals(1, rec.backspaces)
    }

    @Test
    fun hardwareArrowsFollowApplicationCursorMode() {
        val rec = Recorder()
        val et = newView(rec, appCursor = { true })
        assertTrue(et.handleHardwareKey(down(KeyEvent.KEYCODE_DPAD_LEFT)))
        assertEquals(listOf("\u001BOD"), rec.commits)

        val recNormal = Recorder()
        val etNormal = newView(recNormal, appCursor = { false })
        assertTrue(etNormal.handleHardwareKey(down(KeyEvent.KEYCODE_DPAD_LEFT)))
        assertEquals(listOf("\u001B[D"), recNormal.commits)
    }

    @Test
    fun keyUpForTerminalKeysIsConsumedWithoutSideEffects() {
        val rec = Recorder()
        val et = newView(rec)
        assertTrue(et.handleHardwareKey(up(KeyEvent.KEYCODE_NUMPAD_ENTER)))
        assertTrue(et.handleHardwareKey(up(KeyEvent.KEYCODE_DPAD_UP)))
        assertTrue(et.handleHardwareKey(up(KeyEvent.KEYCODE_DEL)))
        assertTrue(rec.commits.isEmpty())
        assertEquals(0, rec.enters)
        assertEquals(0, rec.backspaces)
    }

    @Test
    fun stabilizeBufferClearsLeftoverTextAndSelection() {
        val rec = Recorder()
        val et = newView(rec)
        et.setText("abc")
        et.setSelection(3)
        et.stabilizeBuffer()
        assertEquals("", et.text.toString())
        assertEquals(0, et.selectionStart)
        assertEquals(0, et.selectionEnd)
    }
}
