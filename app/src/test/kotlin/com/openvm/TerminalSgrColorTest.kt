package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SGR color coverage: 16/256/truecolor fg+bg, defaults, invalid params, and
 * the attribute set/clear matrix on [TerminalCellStyle].
 */
class TerminalSgrColorTest {

    /** Fresh emulator per probe so every SGR lands on cell (0, 0). */
    private fun probe(sgr: String): TerminalEmulator {
        val e = TerminalEmulator(rows = 2, cols = 10)
        e.write("\u001B[${sgr}mX")
        return e
    }

    private fun fg(sgr: String): Int = probe(sgr).getActiveLine(0).fgColors[0]

    private fun bg(sgr: String): Int = probe(sgr).getActiveLine(0).bgColors[0]

    private fun fx(sgr: String): Int = probe(sgr).getActiveLine(0).effectAt(0)

    @Test
    fun basicSixteenColors() {
        for (i in 0..7) {
            assertEquals("fg ${30 + i}", fg("${30 + i}"), probe("").colorScheme.color(i))
            assertEquals("bg ${40 + i}", bg("${40 + i}"), probe("").colorScheme.color(i))
            assertEquals("bright fg ${90 + i}", fg("${90 + i}"), probe("").colorScheme.color(8 + i))
            assertEquals("bright bg ${100 + i}", bg("${100 + i}"), probe("").colorScheme.color(8 + i))
        }
    }

    @Test
    fun color256ForegroundAndBackground() {
        val scheme = probe("").colorScheme
        assertEquals(TerminalPalette.get256Color(196, scheme), fg("38;5;196"))
        assertEquals(TerminalPalette.get256Color(21, scheme), bg("48;5;21"))
        // 0/15 boundaries round-trip through the palette.
        assertEquals(scheme.color(0), fg("38;5;0"))
        assertEquals(scheme.color(15), fg("38;5;15"))
        // Colon sub-parameter form matches the semicolon form.
        assertEquals(fg("38;5;196"), fg("38:5:196"))
    }

    @Test
    fun truecolorSemicolonAndColonFormsMatch() {
        val expected = TerminalColorMath.packRgb(196, 43, 28)
        assertEquals(expected, fg("38;2;196;43;28"))
        assertEquals(expected, fg("38:2:196:43:28"))
        assertEquals(expected, bg("48;2;196;43;28"))
        assertEquals(expected, bg("48:2:196:43:28"))
    }

    @Test
    fun invalidExtendedColorParamsAreSafe() {
        val defaultFg = probe("").colorScheme.defaultFg
        // Out-of-range 256 index → default fg, no crash.
        assertEquals(defaultFg, fg("38;5;999"))
        assertEquals(defaultFg, fg("38;5;-1"))
        // Channels clamp into 0..255 instead of wrapping.
        assertEquals(TerminalColorMath.packRgb(255, 0, 12), fg("38;2;999;-5;12"))
        // Truncated truecolor never throws; text still prints.
        val e = probe("38;2;1")
        assertEquals("X", e.getLineText(0).trimEnd())
    }

    @Test
    fun resetAndDefaultColors() {
        val e = TerminalEmulator(rows = 2, cols = 10)
        e.write("\u001B[31;44m")
        e.write("\u001B[m") // bare SGR = reset
        assertEquals(e.defaultFg, e.currentFgColor)
        assertEquals(0, e.currentBgColor) // Color.TRANSPARENT
        e.write("\u001B[38;5;100;48;5;200m")
        e.write("\u001B[39m") // default fg only
        assertEquals(e.defaultFg, e.currentFgColor)
        assertEquals(TerminalPalette.get256Color(200, e.colorScheme), e.currentBgColor)
        e.write("\u001B[49m") // default bg only
        assertEquals(0, e.currentBgColor)
    }

    @Test
    fun attributesSetAndClearMatrix() {
        assertTrue(TerminalCellStyle.has(fx("1"), TerminalCellStyle.BOLD))
        assertTrue(TerminalCellStyle.has(fx("2"), TerminalCellStyle.DIM))
        assertTrue(TerminalCellStyle.has(fx("3"), TerminalCellStyle.ITALIC))
        assertTrue(TerminalCellStyle.has(fx("4"), TerminalCellStyle.UNDERLINE))
        assertTrue(TerminalCellStyle.has(fx("5"), TerminalCellStyle.BLINK))
        assertTrue(TerminalCellStyle.has(fx("7"), TerminalCellStyle.INVERSE))
        assertTrue(TerminalCellStyle.has(fx("8"), TerminalCellStyle.INVISIBLE))
        assertTrue(TerminalCellStyle.has(fx("9"), TerminalCellStyle.STRIKETHROUGH))

        val boldDim = fx("1;2")
        assertTrue(TerminalCellStyle.has(boldDim, TerminalCellStyle.BOLD))
        assertTrue(TerminalCellStyle.has(boldDim, TerminalCellStyle.DIM))

        assertEquals(TerminalCellStyle.NONE, fx("1;22"))
        assertEquals(TerminalCellStyle.NONE, fx("3;23"))
        assertEquals(TerminalCellStyle.NONE, fx("4;24"))
        assertEquals(TerminalCellStyle.NONE, fx("5;25"))
        assertEquals(TerminalCellStyle.NONE, fx("7;27"))
        assertEquals(TerminalCellStyle.NONE, fx("8;28"))
        assertEquals(TerminalCellStyle.NONE, fx("9;29"))
        assertEquals(TerminalCellStyle.NONE, fx("1;2;3;4;5;7;8;9;0")) // trailing 0 resets all
    }

    @Test
    fun combinedColorAndAttributesOnOneCell() {
        val e = probe("1;4;38;2;10;20;30;48;5;17")
        val line = e.getActiveLine(0)
        assertEquals(TerminalColorMath.packRgb(10, 20, 30), line.fgColors[0])
        assertEquals(TerminalPalette.get256Color(17, e.colorScheme), line.bgColors[0])
        assertTrue(TerminalCellStyle.has(line.effectAt(0), TerminalCellStyle.BOLD))
        assertTrue(TerminalCellStyle.has(line.effectAt(0), TerminalCellStyle.UNDERLINE))
    }

    @Test
    fun unknownSgrCodesAreIgnoredWithoutResetting() {
        val e = TerminalEmulator(rows = 2, cols = 10)
        e.write("\u001B[31mA\u001B[99;108;77mB")
        val line = e.getActiveLine(0)
        assertEquals(e.colorScheme.color(1), line.fgColors[0])
        assertEquals(e.colorScheme.color(1), line.fgColors[1]) // still red after unknown codes
    }
}
