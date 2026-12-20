package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Exact 256-color cube / gray-ramp channel math and extended-SGR edge cases
 * (truncated 38/48 params, bright backgrounds, mid-sequence defaults).
 */
class TerminalPaletteSgrMatrixTest {

    private val scheme = TerminalColorScheme.oneDark()

    @Test
    fun colorCubeChannelsFollowXtermMath() {
        // index 16 + 36r + 6g + b, channels scaled 0..255 in steps of 51.
        fun cube(i: Int) = TerminalPalette.get256Color(16 + i, scheme)
        assertEquals(TerminalColorMath.packRgb(0, 0, 0), cube(0))
        assertEquals(TerminalColorMath.packRgb(51, 0, 0), cube(36))
        assertEquals(TerminalColorMath.packRgb(255, 0, 0), cube(180))
        assertEquals(TerminalColorMath.packRgb(0, 255, 0), cube(30))
        assertEquals(TerminalColorMath.packRgb(0, 0, 255), cube(5))
        assertEquals(TerminalColorMath.packRgb(255, 255, 255), cube(215))
    }

    @Test
    fun grayRampMatchesXterm8To238() {
        assertEquals(TerminalColorMath.packRgb(8, 8, 8), TerminalPalette.get256Color(232, scheme))
        assertEquals(TerminalColorMath.packRgb(18, 18, 18), TerminalPalette.get256Color(233, scheme))
        assertEquals(TerminalColorMath.packRgb(238, 238, 238), TerminalPalette.get256Color(255, scheme))
    }

    @Test
    fun extendedColorTruncatedParamsKeepCurrentState() {
        // "38;5" without the color index must not crash or change fg.
        val (fg, bg) = TerminalPalette.applySgr(listOf(38, 5), 0x12345678, 0x87654321.toInt(), scheme)
        assertEquals(0x12345678, fg)
        assertEquals(0x87654321.toInt(), bg)
        // "38;2" with only one channel is equally ignored.
        val (fg2, _) = TerminalPalette.applySgr(listOf(38, 2, 1), 0x12345678, 0, scheme)
        assertEquals(0x12345678, fg2)
    }

    @Test
    fun backgroundExtendedAndBrightForms() {
        val (fg, bg) = TerminalPalette.applySgr(listOf(48, 5, 4), scheme.defaultFg, 0, scheme)
        assertEquals(scheme.color(4), bg)
        assertEquals(scheme.defaultFg, fg)

        val (_, bgRgb) = TerminalPalette.applySgr(listOf(48, 2, 1, 2, 3), 0, 0, scheme)
        assertEquals(TerminalColorMath.packRgb(1, 2, 3), bgRgb)

        val (_, brightBg) = TerminalPalette.applySgr(listOf(105), 0, 0, scheme)
        assertEquals(scheme.color(13), brightBg)
        val (_, brightBgLow) = TerminalPalette.applySgr(listOf(100), 0, 0, scheme)
        assertEquals(scheme.color(8), brightBgLow)
    }

    @Test
    fun defaultColorCodesResetMidSequence() {
        val (fg, bg) = TerminalPalette.applySgr(
            listOf(31, 41, 39, 49),
            scheme.defaultFg,
            scheme.color(0),
            scheme
        )
        assertEquals(scheme.defaultFg, fg)
        assertEquals(0, bg)
    }

    @Test
    fun multipleParamsApplyInOrder() {
        val (fg, _) = TerminalPalette.applySgr(listOf(1, 32), scheme.defaultFg, 0, scheme)
        assertEquals(scheme.color(2), fg)

        val (fg2, _) = TerminalPalette.applySgr(listOf(0, 31), scheme.defaultFg, 0, scheme)
        assertEquals(scheme.color(1), fg2)
    }

    @Test
    fun invalidPaletteSpecFallsBackToDefaultFg() {
        // Index beyond 255 → default fg (never crashes, never leaks other palette entries).
        assertEquals(scheme.defaultFg, TerminalPalette.get256Color(256, scheme))
        assertEquals(scheme.defaultFg, TerminalPalette.get256Color(-7, scheme))
    }
}
