package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CSI edge cases: wrap-pending erase bounds, hostile parameter values,
 * scroll regions / DECOM, tabulation (CHT/CBT), and ':' sub-parameters.
 */
class TerminalCsiEdgeCaseTest {

    private fun emu(rows: Int = 6, cols: Int = 20) = TerminalEmulator(rows = rows, cols = cols)

    private fun line(e: TerminalEmulator, row: Int) = e.getLineText(row).trimEnd()

    // ------------------------------------------------------------------ erase

    @Test
    fun eraseToCursorStartDoesNotCrashAtWrapPending() {
        val e = emu(cols = 10)
        e.write("0123456789") // fills the row → cursorX == cols, wrap pending
        assertEquals(10, e.cursorX)
        assertTrue(e.wrapPending)
        e.write("\u001B[1K") // EL 1: start of line to cursor — must stay in bounds
        assertEquals("", line(e, 0))
        e.write("A") // wrap pending still armed: next glyph wraps
        assertEquals("A", line(e, 1))
    }

    @Test
    fun eraseDisplayToCursorDoesNotCrashAtWrapPending() {
        val e = emu(rows = 4, cols = 10)
        e.write("hello")
        e.write("\u001B[4;10HZ") // last cell of last visible row → wrap pending
        assertTrue(e.wrapPending)
        e.write("\u001B[1J") // ED 1: start of screen to cursor — must stay in bounds
        assertEquals("", line(e, 0))
        assertEquals("", line(e, 3))
    }

    @Test
    fun eraseCharactersAndInsertDeleteClampAtLineEnd() {
        val e = emu(cols = 10)
        e.write("0123456789") // fills the row → wrap pending (cursorX == cols)
        e.write("\u001B[2147483647X") // ECH huge count: erases from the last cell only
        assertEquals("012345678", line(e, 0))
        e.write("\u001B[1G")
        e.write("abcdef")
        e.write("\u001B[1G")
        e.write("\u001B[999P") // DCH huge count
        assertEquals("", line(e, 0))
        e.write("\u001B[1G")
        e.write("abc")
        e.write("\u001B[1G")
        e.write("\u001B[999@") // ICH huge count
        assertEquals("", line(e, 0))
    }

    // ------------------------------------------------------- hostile params

    @Test
    fun cursorForwardOverflowDoesNotInvertCursor() {
        val e = emu()
        e.write("A")
        e.write("\u001B[2147483647C") // cursorX + count overflows Int
        assertEquals(19, e.cursorX)
        e.write("B") // must not throw / go negative
        assertTrue(e.cursorX in 0..20) // 20 == wrap-pending position
        assertEquals("B", e.getLineText(0).substring(19, 20))
    }

    @Test
    fun cursorDownNegativeParamStaysOnScreen() {
        val e = emu()
        e.write("\u001B[3;5H")
        e.write("\u001B[-3B") // negative count must not move above row 0
        e.write("X")
        assertTrue(e.cursorY in 0 until 6)
        assertEquals(2, e.cursorY)
    }

    @Test
    fun insertAndDeleteLineHugeCountsTerminateQuickly() {
        val e = emu(rows = 6, cols = 10)
        e.write("L1\r\nL2\r\nL3\r\nL4\r\nL5\r\nL6")
        e.write("\u001B[1;1H")
        e.write("\u001B[2147483647L") // clamped to the region height
        assertEquals("", line(e, 0))
        e.write("\u001B[1;1H")
        e.write("\u001B[2147483647M")
        assertEquals("", line(e, 5))
    }

    @Test
    fun scrollUpAndDownHugeCountsTerminateQuickly() {
        val e = emu(rows = 6, cols = 10)
        e.write("L1\r\nL2\r\nL3\r\nL4\r\nL5\r\nL6")
        e.write("\u001B[2147483647S")
        e.write("\u001B[2147483647T")
        // After scrolling a full region up and back down everything is blank.
        for (row in 0 until 6) assertEquals("", line(e, row))
    }

    @Test
    fun cupClampsBeyondScreenAndZeroParams() {
        val e = emu(rows = 6, cols = 20)
        e.write("\u001B[99;99H")
        assertEquals(5, e.cursorY)
        assertEquals(19, e.cursorX)
        e.write("\u001B[0;0H")
        assertEquals(0, e.cursorY)
        assertEquals(0, e.cursorX)
    }

    // ---------------------------------------------------- scroll region ops

    @Test
    fun insertLineOutsideScrollRegionIsIgnored() {
        val e = emu(rows = 8, cols = 10)
        e.write("TOP\r\n")
        e.write("\u001B[3;6r") // margins rows 3-6 (1-based); cursor homes to (0,0)
        assertEquals(0, e.cursorY)
        e.write("\u001B[1L") // above the region — ignored
        assertEquals("TOP", line(e, 0))
    }

    @Test
    fun deleteLineBelowScrollRegionIsIgnored() {
        val e = emu(rows = 8, cols = 10)
        e.write("\u001B[3;6r")
        e.write("\u001B[8;1HBOT") // below bottomMargin
        e.write("\u001B[8;1H")
        e.write("\u001B[1M") // outside the region — ignored
        assertEquals("BOT", line(e, 7))
    }

    @Test
    fun decstbmHomesCursorAfterSettingMargins() {
        val e = emu(rows = 8, cols = 10)
        e.write("\u001B[4;5H")
        assertEquals(3, e.cursorY)
        assertEquals(4, e.cursorX)
        e.write("\u001B[2;7r")
        assertEquals(0, e.cursorY)
        assertEquals(0, e.cursorX)
    }

    @Test
    fun decstbmDegenerateRegionResetsToFullScreen() {
        val e = emu(rows = 8, cols = 10)
        e.write("\u001B[2;7r")
        assertEquals(1, e.topMargin)
        assertEquals(6, e.bottomMargin)
        e.write("\u001B[5;4r") // top > bottom — ignored, margins reset
        assertEquals(0, e.topMargin)
        assertEquals(7, e.bottomMargin)
    }

    @Test
    fun originModeCupIsRelativeToMargins() {
        val e = emu(rows = 8, cols = 10)
        e.write("\u001B[3;6r") // topMargin = 2, bottomMargin = 5
        e.write("\u001B[?6h") // DECOM
        e.write("\u001B[1;1H")
        assertEquals(2, e.cursorY)
        assertEquals(0, e.cursorX)
        e.write("\u001B[99;1H") // clamped to bottomMargin
        assertEquals(5, e.cursorY)
        e.write("\u001B[?6l")
        e.write("\u001B[1;1H")
        assertEquals(0, e.cursorY)
    }

    @Test
    fun reverseIndexScrollsRegionDownAtTopMargin() {
        val e = emu(rows = 6, cols = 10)
        e.write("\u001B[2;4r") // rows 2-4 (1-based)
        e.write("\u001B[3;1HAAA") // row 3 (index 2) inside region
        e.write("\u001B[2;1H") // top margin row (index 1)
        e.write("\u001BM") // RI at top margin → scroll region down
        assertEquals("AAA", line(e, 3)) // pushed down one row
        assertEquals("", line(e, 1))
    }

    @Test
    fun lineFeedAtBottomMarginScrollsOnlyTheRegion() {
        val e = emu(rows = 6, cols = 10)
        e.write("top\r\n")
        e.write("\u001B[2;4r")
        e.write("\u001B[4;1H\r") // bottom margin row (index 3)
        val scrollbackBefore = e.getScrollbackSize()
        e.write("\n")
        assertEquals(scrollbackBefore, e.getScrollbackSize()) // region scroll ≠ scrollback
        assertEquals("top", line(e, 0))
    }

    // ------------------------------------------------------------- tabs

    @Test
    fun tabStopsDefaultEveryEightColumns() {
        val e = emu(cols = 20)
        e.write("\t")
        assertEquals(7, e.cursorX)
        e.write("\t")
        assertEquals(15, e.cursorX)
        e.write("\t") // no stop beyond → right margin
        assertEquals(19, e.cursorX)
    }

    @Test
    fun htsTbcAndChtCbtManipulateTabStops() {
        val e = emu(cols = 20)
        e.write("\u001B[4G") // col 4 → cursorX = 3
        e.write("\u001BH") // HTS at column 4
        e.write("\u001B[1G")
        e.write("\t")
        assertEquals(3, e.cursorX)
        e.write("\u001B[2I") // CHT 2 → stops 7 → 15
        assertEquals(15, e.cursorX)
        e.write("\u001B[1Z") // CBT 1 → back to 7
        assertEquals(7, e.cursorX)
        e.write("\u001B[1Z") // CBT 1 → back to the custom stop at 3
        assertEquals(3, e.cursorX)
        e.write("\u001B[4G")
        e.write("\u001B[0g") // TBC at cursor
        e.write("\u001B[1G")
        e.write("\t")
        assertEquals(7, e.cursorX) // custom stop cleared
        e.write("\u001B[3g") // TBC 3 — clear all
        e.write("\u001B[1G")
        e.write("\t")
        assertEquals(19, e.cursorX)
    }

    // ---------------------------------------------------- sub-parameters

    @Test
    fun sgrColonTruecolorMatchesSemicolonForm() {
        val semicolon = emu(cols = 10)
        semicolon.write("\u001B[38;2;10;20;30mX")
        val colon = emu(cols = 10)
        colon.write("\u001B[38:2:10:20:30mX")
        assertEquals(
            semicolon.getActiveLine(0).fgColors[0],
            colon.getActiveLine(0).fgColors[0]
        )
        assertEquals(TerminalColorMath.packRgb(10, 20, 30), colon.getActiveLine(0).fgColors[0])
    }

    @Test
    fun sgrColon256ColorIsParsed() {
        val e = emu(cols = 10)
        e.write("\u001B[38:5:196mX")
        assertEquals(
            TerminalPalette.get256Color(196, e.colorScheme),
            e.getActiveLine(0).fgColors[0]
        )
    }

    @Test
    fun decscusrWithSpaceIntermediateSelectsShape() {
        val e = emu()
        e.write("\u001B[3 q")
        assertEquals(TerminalCursorShape.UNDERLINE, e.cursorShape)
        e.write("\u001B[5 q")
        assertEquals(TerminalCursorShape.BAR, e.cursorShape)
        e.write("\u001B[1 q")
        assertEquals(TerminalCursorShape.BLOCK, e.cursorShape)
        // Plain (no-space) form still accepted.
        e.write("\u001B[4q")
        assertEquals(TerminalCursorShape.UNDERLINE, e.cursorShape)
    }

    @Test
    fun privateQuestionPrefixStillParses() {
        val e = emu()
        e.write("\u001B[?25l")
        assertFalse(e.isCursorVisible)
        e.write("\u001B[?25h")
        assertTrue(e.isCursorVisible)
    }

    @Test
    fun sgrWithEmptyAndGarbageSegmentsIsTolerated() {
        val e = emu(cols = 10)
        e.write("\u001B[;31mX") // empty leading param = 0 (reset), then red
        assertEquals(e.colorScheme.color(1), e.getActiveLine(0).fgColors[0])
        e.write("\u001B[31;99mzZ") // unknown SGR code ignored, text still prints
        assertEquals("XzZ", line(e, 0))
    }
}
