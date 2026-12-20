package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Extra xterm mouse encodings: legacy release (button 3), urxvt 1015 form,
 * motion events, and scroll-sequence clamping.
 */
class TerminalMouseEncodingExtraTest {

    private fun enc(
        col: Int,
        row: Int,
        button: Int,
        isRelease: Boolean = false,
        isMotion: Boolean = false,
        cols: Int = 80,
        rows: Int = 24,
        sgrMode: Boolean = false,
        urxvtMode: Boolean = false
    ) = TerminalMouseEncoder.buildMouseEvent(
        col = col, row = row, button = button,
        isRelease = isRelease, isMotion = isMotion,
        cols = cols, rows = rows,
        sgrMode = sgrMode, urxvtMode = urxvtMode
    )

    @Test
    fun legacyReleaseIsEncodedAsButton3() {
        // X10/normal protocols have no release event; xterm reports button 3 (35).
        assertEquals("\u001B[M#!!", enc(col = 1, row = 1, button = 0, isRelease = true))
        // 32+3='#', 32+33='A', 32+1='!' — release replaces the button, coords unchanged.
        assertEquals("\u001B[M#A!", enc(col = 33, row = 1, button = 1, isRelease = true))
    }

    @Test
    fun legacyPressAndWheelEncoding() {
        assertEquals("\u001B[M !!", enc(col = 1, row = 1, button = 0))
        assertEquals("\u001B[M\"!!", enc(col = 1, row = 1, button = 2))
        assertEquals("\u001B[M`!!", enc(col = 1, row = 1, button = 64)) // wheel up
        assertEquals("\u001B[Ma!!", enc(col = 1, row = 1, button = 65)) // wheel down
    }

    @Test
    fun legacyMotionEncoding() {
        // Motion with button 0 held: cb = 32 → byte 64 ('@').
        assertEquals("\u001B[M@!!", enc(col = 1, row = 1, button = 0, isMotion = true))
        // Motion with no button: cb = 35 → byte 67 ('C').
        assertEquals("\u001B[MC!!", enc(col = 1, row = 1, button = -1, isMotion = true))
    }

    @Test
    fun urxvtEncodingUsesDecimalFormAndFixedM() {
        assertEquals("\u001B[0;10;5M", enc(col = 10, row = 5, button = 0, urxvtMode = true))
        // Release stays Cb = 3 with the 'M' terminator (1015 has no 'm' form).
        assertEquals("\u001B[3;10;5M", enc(col = 10, row = 5, button = 0, isRelease = true, urxvtMode = true))
        // Motion with button 0 held: Cb = 32.
        assertEquals("\u001B[32;10;5M", enc(col = 10, row = 5, button = 0, isMotion = true, urxvtMode = true))
        // Wheel up: Cb = 64.
        assertEquals("\u001B[64;10;5M", enc(col = 10, row = 5, button = 64, urxvtMode = true))
    }

    @Test
    fun sgrReleaseStillUsesLowercaseM() {
        assertEquals("\u001B[<0;10;5m", enc(col = 10, row = 5, button = 0, isRelease = true, sgrMode = true))
        assertEquals("\u001B[<32;10;5M", enc(col = 10, row = 5, button = 0, isMotion = true, sgrMode = true))
    }

    @Test
    fun emulatorMouseEncodingReflectsEnabledModes() {
        val e = TerminalEmulator(rows = 24, cols = 80)
        // No mode enabled → default legacy X10 form.
        assertEquals("\u001B[M !!", e.buildMouseEvent(col = 1, row = 1, button = 0, isRelease = false))
        e.write("\u001B[?1000h") // mouse reporting (legacy)
        assertEquals("\u001B[M#!!", e.buildMouseEvent(col = 1, row = 1, button = 0, isRelease = true))
        e.write("\u001B[?1006h") // SGR extended
        assertEquals("\u001B[<0;1;1m", e.buildMouseEvent(col = 1, row = 1, button = 0, isRelease = true))
    }

    @Test
    fun scrollSequencesClampStepCount() {
        val seq = TerminalMouseEncoder.buildScrollSequences(
            steps = 1000,
            col = 3,
            row = 4,
            cols = 80,
            rows = 24,
            mouseReportingEnabled = true,
            alternateBuffer = true,
            alternateScrollMode = false,
            sgrMode = true,
            urxvtMode = false
        )
        val wheel = "\u001B[<64;3;4M"
        val up = "\u001B[A"
        assertEquals(30, seq.split(wheel).size - 1)
        assertEquals(30, seq.split(up).size - 1)
    }

    @Test
    fun scrollDownWithoutMouseEmitsArrowDownOnly() {
        val seq = TerminalMouseEncoder.buildScrollSequences(
            steps = -2,
            col = 1,
            row = 1,
            cols = 80,
            rows = 24,
            mouseReportingEnabled = false,
            alternateBuffer = true,
            alternateScrollMode = false,
            sgrMode = false,
            urxvtMode = false
        )
        assertEquals("\u001B[B\u001B[B", seq)
    }
}
