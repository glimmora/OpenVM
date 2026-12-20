package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DECAWM wrap-pending semantics, DECSC/DECRC, ESC-level sequences
 * (RIS / HTS / intermediates / SS2-SS3), 8-bit C1, and DCS swallowing.
 */
class TerminalWrapAndEscTest {

    private fun emu(rows: Int = 4, cols: Int = 10) = TerminalEmulator(rows = rows, cols = cols)

    private fun line(e: TerminalEmulator, row: Int) = e.getLineText(row).trimEnd()

    // ------------------------------------------------------------ wrap

    @Test
    fun autowrapOnWrapsAfterLastColumn() {
        val e = emu()
        e.write("0123456789")
        assertTrue(e.wrapPending)
        assertEquals(10, e.cursorX)
        e.write("X")
        assertFalse(e.wrapPending)
        assertEquals(1, e.cursorX) // cursor sits right after the wrapped glyph
        assertEquals(1, e.cursorY)
        assertEquals("X", line(e, 1))
    }

    @Test
    fun autowrapOffOverwritesLastColumn() {
        val e = emu()
        e.write("\u001B[?7l")
        e.write("0123456789")
        assertTrue(e.wrapPending)
        e.write("XY") // both glyphs land on the last cell
        assertEquals(0, e.cursorY)
        assertEquals("012345678Y", line(e, 0))
    }

    @Test
    fun backspaceAtWrapPendingStaysOnLastColumn() {
        val e = emu()
        e.write("0123456789")
        e.write("\b")
        assertFalse(e.wrapPending)
        assertEquals(9, e.cursorX)
        assertEquals("0123456789", line(e, 0))
    }

    @Test
    fun cubAtWrapPendingCancelsPendingFirst() {
        val e = emu()
        e.write("0123456789")
        e.write("\u001B[3D") // first step cancels the pending flag, then 2 more
        assertEquals(7, e.cursorX)
        assertEquals("0123456789", line(e, 0)) // content untouched
    }

    @Test
    fun carriageReturnAndLineFeedClearWrapPending() {
        val e = emu()
        e.write("0123456789")
        e.write("\rX") // CR clears the pending wrap; X overwrites column 0
        assertEquals("X12345678", line(e, 0).substring(0, 9))
        assertEquals(0, e.cursorY)
    }

    @Test
    fun wideCharAtLastColumnWrapsWholeGlyph() {
        val e = emu()
        e.write("123456789中") // wide char does not fit col 10 → wraps whole glyph
        assertEquals("中", line(e, 1))
        assertEquals(2, e.cursorX)
    }

    // ------------------------------------------------- save/restore cursor

    @Test
    fun decscDecrcRestorePositionAndAttributes() {
        val e = emu()
        e.write("\u001B[2;3H")
        e.write("\u001B[1;31m")
        e.write("\u001B7") // DECSC
        e.write("\u001B[4;9H")
        e.write("\u001B[0;34m")
        e.write("\u001B8") // DECRC
        assertEquals(2, e.cursorX)
        assertEquals(1, e.cursorY)
        assertEquals(e.colorScheme.color(1), e.currentFgColor)
        assertTrue(TerminalCellStyle.has(e.currentEffects, TerminalCellStyle.BOLD))
    }

    @Test
    fun ansiSaveRestoreCsiSU() {
        val e = emu()
        e.write("\u001B[3;4H")
        e.write("\u001B[s")
        e.write("\u001B[1;1H")
        e.write("\u001B[u")
        assertEquals(3, e.cursorX)
        assertEquals(2, e.cursorY)
    }

    // ---------------------------------------------------- ESC sequences

    @Test
    fun risClearsScreenScrollbackAndModes() {
        val e = emu(rows = 4, cols = 10)
        e.write("hello\r\nworld\r\nbye\r\nend\r\nextra") // pushes one line into scrollback
        assertTrue(e.getScrollbackSize() >= 1)
        e.write("\u001B[?25l") // cursor off
        e.write("\u001B[?2004h") // bracketed paste on
        e.write("\u001B[?1h") // application cursor keys
        e.write("\u001B[?7l") // autowrap off
        e.write("\u001B]0;ttl\u0007") // title
        e.write("\u001Bc") // RIS
        assertEquals("", line(e, 0))
        assertEquals(0, e.cursorX)
        assertEquals(0, e.cursorY)
        assertEquals(0, e.getScrollbackSize())
        assertTrue(e.isCursorVisible)
        assertFalse(e.bracketedPaste)
        assertFalse(e.applicationCursorKeys)
        assertTrue(e.autowrap)
        assertEquals("", e.windowTitle)
    }

    @Test
    fun risLeavesAlternateBuffer() {
        val e = emu()
        e.write("\u001B[?1049h")
        e.write("alt")
        e.write("\u001Bc")
        assertFalse(e.isAlternateBuffer)
        assertEquals("", line(e, 0))
    }

    @Test
    fun decalnEscapeIsConsumedWithoutJunk() {
        val e = emu()
        e.write("\u001B#8") // DECALN — swallowed (not painted as '#8')
        assertEquals("", line(e, 0))
        e.write("ok")
        assertEquals("ok", line(e, 0))
    }

    @Test
    fun escSpaceSequenceIsConsumed() {
        val e = emu()
        e.write("\u001B F") // select 7-bit controls — swallowed
        assertEquals("", line(e, 0))
        e.write("k")
        assertEquals("k", line(e, 0))
    }

    @Test
    fun unknownEscFinalIsSwallowedNotPrinted() {
        val e = emu()
        e.write("\u001Bz!") // 'z' unknown final consumed; '!' prints normally
        assertEquals("!", line(e, 0))
    }

    @Test
    fun loneEscFollowedByControlStillExecutesControl() {
        val e = emu()
        e.write("A\u001B\nB")
        assertEquals("A", line(e, 0))
        assertEquals("B", line(e, 1))
    }

    @Test
    fun ss2AndSs3AreConsumed() {
        val e = emu()
        e.write("\u001BN") // SS2
        e.write("\u001BO") // SS3
        assertEquals("", line(e, 0))
        e.write("x")
        assertEquals("x", line(e, 0))
    }

    @Test
    fun charsetDesignationIsConsumed() {
        val e = emu()
        e.write("\u001B(B\u001B)0") // DEC ASCll / DEC special graphics
        assertEquals("", line(e, 0))
        e.write("v")
        assertEquals("v", line(e, 0))
    }

    // ------------------------------------------------------------- C1

    @Test
    fun c1CsiBehavesLikeEscCsi() {
        val e = emu()
        e.write("\u009B31mX") // 8-bit CSI + SGR 31
        assertEquals(e.colorScheme.color(1), e.getActiveLine(0).fgColors[0])
        e.write("\u009B2;3H")
        assertEquals(1, e.cursorY)
        assertEquals(2, e.cursorX)
    }

    @Test
    fun c1OscBehavesLikeEscOsc() {
        val e = emu()
        e.write("\u009D0;Title\u0007")
        assertEquals("Title", e.windowTitle)
    }

    @Test
    fun c1StAndDcsAreHarmless() {
        val e = emu()
        e.write("\u009C") // stray ST
        e.write("\u00901;2qpayload\u009C") // 8-bit DCS … ST — swallowed
        e.write("T")
        assertEquals("T", line(e, 0))
    }

    // ------------------------------------------------------------- DCS

    @Test
    fun dcsPayloadIsSwallowedUntilSt() {
        val e = emu()
        e.write("\u001BPq#0;2;0;0;0#0~~\u001B\\")
        e.write("after")
        assertEquals("after", line(e, 0))
    }

    @Test
    fun dcsTerminatedByBelIsSwallowed() {
        val e = emu()
        e.write("\u0090P0;1|data\u0007")
        e.write("after")
        assertEquals("after", line(e, 0))
    }

    // -------------------------------------------------- IND / NEL / RI

    @Test
    fun indMovesDownAndScrollsAtBottom() {
        val e = emu(rows = 3, cols = 10)
        e.write("a\r\nb\r\nc")
        e.write("\u001BD") // IND at bottom → scroll
        assertEquals("b", line(e, 0))
        assertTrue(e.getScrollbackSize() >= 1)
    }

    @Test
    fun nelResetsColumnAndMovesDown() {
        val e = emu()
        e.write("abc\u001BE") // NEL
        assertEquals(0, e.cursorX)
        assertEquals(1, e.cursorY)
    }

    @Test
    fun riAtTopOfScreenScrollsDown() {
        val e = emu(rows = 3, cols = 10)
        e.write("top\r\nmid\r\nbot")
        e.write("\u001B[1;1H")
        e.write("\u001BM") // RI at row 0 → scroll down
        assertEquals("top", line(e, 1))
        assertEquals("", line(e, 0))
    }
}
