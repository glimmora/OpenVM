package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Extra-key dispatch ([TerminalInputSupport.onTerminalKeyPressed]) and the
 * modifier-state machine of the session-facing
 * [TerminalInputSupport.writeToTerminal] overload (one-shot flags clear after a
 * single-character key, Enter marks the session busy and hides the caret on
 * the UI thread, paste payloads never consume modifiers).
 */
class TerminalExtraKeyDispatchTest {

    private class Harness {
        val written = mutableListOf<String>()
        var ctrl = false
        var alt = false
        var shift = false
        var fn = false
        var copyCount = 0
        var pasteCount = 0

        fun dispatch(
            keyName: String,
            applicationCursor: Boolean = false,
            onCopy: (() -> Unit)? = null,
            onPaste: (() -> Unit)? = null
        ) = TerminalInputSupport.onTerminalKeyPressed(
            keyName = keyName,
            writeToTerminal = { written += it },
            toggleCtrl = { ctrl = !ctrl },
            toggleAlt = { alt = !alt },
            toggleShift = { shift = !shift },
            toggleFn = { fn = !fn },
            applicationCursor = applicationCursor,
            onCopy = onCopy,
            onPaste = onPaste
        )
    }

    @Test
    fun modifierKeysToggleStateOnly() {
        val h = Harness()
        h.dispatch("CTRL")
        assertTrue(h.ctrl)
        h.dispatch("CTRL")
        assertFalse(h.ctrl)
        h.dispatch("ALT")
        h.dispatch("SHIFT")
        h.dispatch("FN")
        assertTrue(h.alt && h.shift && h.fn)
        assertTrue(h.written.isEmpty())
    }

    @Test
    fun copyFallsBackToCtrlCWithoutClipboardHook() {
        val h = Harness()
        h.dispatch("COPY")
        assertEquals(listOf("\u0003"), h.written)
    }

    @Test
    fun copyUsesClipboardHookWhenProvided() {
        val h = Harness()
        h.dispatch("COPY", onCopy = { h.copyCount++ })
        assertTrue(h.written.isEmpty())
        assertEquals(1, h.copyCount)
    }

    @Test
    fun pasteUsesClipboardHookWhenProvided() {
        val h = Harness()
        h.dispatch("PASTE", onPaste = { h.pasteCount++ })
        assertTrue(h.written.isEmpty())
        assertEquals(1, h.pasteCount)
    }

    @Test
    fun saveSendsXoff() {
        val h = Harness()
        h.dispatch("SAVE")
        assertEquals(listOf("\u0013"), h.written)
    }

    @Test
    fun chromeActionsAreIgnored() {
        val h = Harness()
        h.dispatch("SETTINGS_ACTION")
        h.dispatch("SFTP_ACTION")
        h.dispatch("MACRO_ACTION")
        assertTrue(h.written.isEmpty())
    }

    @Test
    fun namedKeysMapToEscapeSequences() {
        val h = Harness()
        h.dispatch("ESC")
        h.dispatch("TAB")
        h.dispatch("UP")
        h.dispatch("F12")
        h.dispatch("PGDN")
        assertEquals(
            listOf("\u001B", "\t", "\u001B[A", "\u001B[24~", "\u001B[6~"),
            h.written
        )
    }

    @Test
    fun namedKeysRespectApplicationCursorMode() {
        val h = Harness()
        h.dispatch("LEFT", applicationCursor = true)
        h.dispatch("HOME", applicationCursor = true)
        assertEquals(listOf("\u001BOD", "\u001BOH"), h.written)
    }

    @Test
    fun unknownKeyFallsBackToPayloadResolution() {
        val h = Harness()
        h.dispatch("hello")
        h.dispatch("Ctrl+A")
        assertEquals(listOf("hello", "\u0001"), h.written)
    }

    @Test
    fun writeToTerminalClearsEachOneShotModifier() {
        val bridge = TerminalBridge()
        val session = TerminalSession("s1", "Tab 1", "", emptyArray(), emptyArray(), bridge)
        var hideCursorCalls = 0

        fun run(command: String, m: ModState) {
            TerminalInputSupport.writeToTerminal(
                command = command,
                sessions = listOf(session),
                activeSessionIndex = 0,
                isShiftActive = { m.shift },
                setShiftActive = { m.shift = it },
                isFnActive = { m.fn },
                setFnActive = { m.fn = it },
                isCtrlActive = { m.ctrl },
                setCtrlActive = { m.ctrl = it },
                isAltActive = { m.alt },
                setAltActive = { m.alt = it },
                hideCursor = { hideCursorCalls++ },
                runOnUiThread = { it() }
            )
        }

        // Shift uppercases a lowercase letter and clears the flag.
        val shiftOnly = ModState(shift = true)
        run("a", shiftOnly)
        assertFalse(shiftOnly.shift)
        assertFalse(shiftOnly.fn || shiftOnly.ctrl || shiftOnly.alt)

        // Fn digit → F-key mapping consumes the flag.
        val fnOnly = ModState(fn = true)
        run("1", fnOnly)
        assertFalse(fnOnly.fn)

        // Ctrl letter → control byte consumes the flag.
        val ctrlOnly = ModState(ctrl = true)
        run("c", ctrlOnly)
        assertFalse(ctrlOnly.ctrl)

        // Alt letter → ESC-prefix consumes the flag.
        val altOnly = ModState(alt = true)
        run("x", altOnly)
        assertFalse(altOnly.alt)

        // Enter: session marked busy, caret hidden on the UI thread, no flags touched.
        val none = ModState()
        run("\r", none)
        assertTrue(session.isCommandRunning)
        assertEquals(1, hideCursorCalls)
        assertFalse(none.shift || none.fn || none.ctrl || none.alt)
    }

    @Test
    fun writeToTerminalMultiCharPayloadKeepsModifiers() {
        val bridge = TerminalBridge()
        val session = TerminalSession("s2", "Tab 2", "", emptyArray(), emptyArray(), bridge)
        val m = ModState(shift = true, fn = true, ctrl = true, alt = true)

        TerminalInputSupport.writeToTerminal(
            command = "pasted text",
            sessions = listOf(session),
            activeSessionIndex = 0,
            isShiftActive = { m.shift },
            setShiftActive = { m.shift = it },
            isFnActive = { m.fn },
            setFnActive = { m.fn = it },
            isCtrlActive = { m.ctrl },
            setCtrlActive = { m.ctrl = it },
            isAltActive = { m.alt },
            setAltActive = { m.alt = it },
            hideCursor = { },
            runOnUiThread = { it() }
        )

        // Paste payloads are multi-char: one-shot modifiers survive for the next key.
        assertTrue(m.shift && m.fn && m.ctrl && m.alt)
        assertFalse(session.isCommandRunning)
    }

    @Test
    fun writeToTerminalIgnoresInvalidSessionIndex() {
        val bridge = TerminalBridge()
        val session = TerminalSession("s3", "Tab 3", "", emptyArray(), emptyArray(), bridge)
        val m = ModState(shift = true)

        TerminalInputSupport.writeToTerminal(
            command = "a",
            sessions = listOf(session),
            activeSessionIndex = 5,
            isShiftActive = { m.shift },
            setShiftActive = { m.shift = it },
            isFnActive = { m.fn },
            setFnActive = { m.fn = it },
            isCtrlActive = { m.ctrl },
            setCtrlActive = { m.ctrl = it },
            isAltActive = { m.alt },
            setAltActive = { m.alt = it },
            hideCursor = { },
            runOnUiThread = { it() }
        )

        // Out-of-range index returns before touching modifier state or the session.
        assertTrue(m.shift)
        assertFalse(session.isCommandRunning)
    }

    private class ModState(
        var shift: Boolean = false,
        var fn: Boolean = false,
        var ctrl: Boolean = false,
        var alt: Boolean = false
    )
}
