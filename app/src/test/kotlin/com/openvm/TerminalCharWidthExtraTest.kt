package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Extra width-table edge cases: vertical forms (previously mis-classified as
 * zero-width), regional indicators, variation selectors, fullwidth forms.
 */
class TerminalCharWidthExtraTest {

    @Test
    fun verticalPresentationFormsAreWide() {
        // U+FE30..FE4F are wide CJK presentation forms, not combining marks.
        assertEquals(2, TerminalCharWidth.charWidth(0xFE30))
        assertEquals(2, TerminalCharWidth.charWidth(0xFE35))
        assertEquals(2, TerminalCharWidth.charWidth(0xFE44))
        assertEquals(2, TerminalCharWidth.charWidth(0xFE4F))
        // U+FE10..FE19 (vertical forms) stay wide too.
        assertEquals(2, TerminalCharWidth.charWidth(0xFE19))
    }

    @Test
    fun regionalIndicatorsTakeOneColumnEach() {
        // A flag is two regional indicators → two cells total (wcwidth model),
        // not zero-width (invisible) glyphs.
        assertEquals(1, TerminalCharWidth.charWidth(0x1F1FA))
        assertEquals(1, TerminalCharWidth.charWidth(0x1F1F8))
        assertEquals(1, TerminalCharWidth.charWidth(0x1F1E6))
        assertEquals(1, TerminalCharWidth.charWidth(0x1F1FF))
    }

    @Test
    fun variationSelectorsAndJoinersAreZeroWidth() {
        assertEquals(0, TerminalCharWidth.charWidth(0xFE0F)) // VS16
        assertEquals(0, TerminalCharWidth.charWidth(0xFE00)) // VS1
        assertEquals(0, TerminalCharWidth.charWidth(0x200D)) // ZWJ
        assertEquals(0, TerminalCharWidth.charWidth(0x200B)) // ZWSP
        assertEquals(0, TerminalCharWidth.charWidth(0xE0100)) // Tag sequence start
    }

    @Test
    fun combiningDiacriticsAreZeroWidth() {
        assertEquals(0, TerminalCharWidth.charWidth(0x0300)) // grave
        assertEquals(0, TerminalCharWidth.charWidth(0x0301)) // acute
        assertEquals(0, TerminalCharWidth.charWidth(0x0591)) // Hebrew accent
        assertEquals(0, TerminalCharWidth.charWidth(0x3099)) // katakana voiced
    }

    @Test
    fun fullwidthAndWideBlocks() {
        assertEquals(2, TerminalCharWidth.charWidth(0xFF01)) // ！
        assertEquals(2, TerminalCharWidth.charWidth(0xFFE0)) // ￠
        assertEquals(2, TerminalCharWidth.charWidth(0x4E2D)) // 中
        assertEquals(2, TerminalCharWidth.charWidth(0x3042)) // あ
        assertEquals(2, TerminalCharWidth.charWidth(0xD55C)) // 한
        assertEquals(2, TerminalCharWidth.charWidth(0x1FA70)) // extended pictograph
    }

    @Test
    fun combiningMarkDoesNotAdvanceCursor() {
        val e = TerminalEmulator(rows = 2, cols = 10)
        e.write("e\u0301x") // e + combining acute + x
        assertEquals("ex", e.getLineText(0).trimEnd()) // mark overlays its base cell
        assertEquals(2, e.cursorX)
    }

    @Test
    fun flagEmojiOccupiesTwoCells() {
        val e = TerminalEmulator(rows = 2, cols = 10)
        e.write("\uD83C\uDDFA\uD83C\uDDF8!") // US flag + '!'
        assertEquals(3, e.cursorX) // 1 + 1 + 1 columns
    }
}
