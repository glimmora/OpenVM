package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Emulator-side resize semantics: primary content preserved, alt grid wiped,
 * cursor clamped, tab stops carried over, scrollback re-wrapped.
 * (PTY/SIGWINCH propagation itself is native — see terminal.cpp TIOCSWINSZ.)
 */
class TerminalEmulatorResizeTest {

    private fun line(e: TerminalEmulator, row: Int) = e.getLineText(row).trimEnd()

    @Test
    fun resizePreservesPrimaryTopLeftContent() {
        val e = TerminalEmulator(rows = 6, cols = 10)
        e.write("hello\r\nworld")
        e.resize(8, 20)
        assertEquals("hello", line(e, 0))
        assertEquals("world", line(e, 1))
        assertEquals(8, e.rows)
        assertEquals(20, e.cols)
    }

    @Test
    fun resizeWipesAlternateGridForCleanTuiRedraw() {
        val e = TerminalEmulator(rows = 6, cols = 10)
        e.write("\u001B[?1049h")
        e.write("\u001B[HTUI header")
        assertEquals("TUI header", line(e, 0))
        e.resize(10, 24)
        assertTrue(e.isAlternateBuffer)
        assertEquals("", line(e, 0)) // stale rows must not survive a geometry change
    }

    @Test
    fun resizeClampsCursorIntoNewBounds() {
        val e = TerminalEmulator(rows = 4, cols = 10)
        e.write("\u001B[4;10HX") // bottom-right cell → cursor at (3, 10) wrap-pending
        e.resize(2, 6)
        assertTrue(e.cursorX in 0..6)
        assertTrue(e.cursorY in 0 until 2)
        assertEquals(false, e.wrapPending)
    }

    @Test
    fun resizeCarriesCustomTabStopsAndExtendsDefaults() {
        val e = TerminalEmulator(rows = 4, cols = 10)
        e.write("\u001B[4G") // cursorX = 3
        e.write("\u001BH") // custom stop at column 4
        e.resize(4, 20)
        e.write("\u001B[1G")
        e.write("\t")
        assertEquals(3, e.cursorX) // custom stop survived
        e.write("\u001B[4G")
        e.write("\u001B[0g") // clear it again
        e.write("\u001B[1G")
        e.write("\t")
        assertEquals(7, e.cursorX) // default every-8 stops still present
        e.write("\t")
        assertEquals(15, e.cursorX) // grown columns got default stops
    }

    @Test
    fun resizeRewrapsScrollbackLinesToNewWidth() {
        val e = TerminalEmulator(rows = 3, cols = 10)
        e.write("L0\r\nL1\r\nL2\r\nL3") // L0 scrolls into history
        assertTrue(e.getScrollbackSize() >= 1)
        val oldLine = e.getScrollbackLine(0)
        assertEquals(10, oldLine.chars.size)
        e.resize(5, 16)
        val newLine = e.getScrollbackLine(0)
        assertEquals(16, newLine.chars.size)
        assertEquals("L0", newLine.toText().trimEnd())
    }

    @Test
    fun resizeResetsScrollRegionToFullScreen() {
        val e = TerminalEmulator(rows = 6, cols = 10)
        e.write("\u001B[2;4r")
        assertEquals(1, e.topMargin)
        assertEquals(3, e.bottomMargin)
        e.resize(8, 12)
        assertEquals(0, e.topMargin)
        assertEquals(7, e.bottomMargin)
    }
}
