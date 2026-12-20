package com.openvm

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cell-grid → styled line rendering: span run boundaries (including surrogate
 * pairs for wide glyphs), inverse-video / dim math, invisible cells, and the
 * selection / transcript text extraction helpers.
 */
class TerminalLineRenderStyleTest {

    private val scheme = TerminalColorScheme.oneDark()

    private fun line(
        text: String,
        fgFill: Int = scheme.defaultFg,
        bgFill: Int = 0,
        effects: Int = TerminalCellStyle.NONE
    ): TerminalEmulator.ScreenLine {
        val l = TerminalEmulator.ScreenLine(text.length)
        for (i in text.indices) {
            l.chars[i] = text[i].code
            l.fgColors[i] = fgFill
            l.bgColors[i] = bgFill
            l.effects[i] = effects
        }
        return l
    }

    @Test
    fun defaultFgCellsLeaveColorUnspecified() {
        val out = TerminalLineRender.toAnnotated(line("hi"), scheme.defaultFg)
        assertEquals("hi", out.text)
        // A run exists (text/bold state) but the color stays unspecified so the
        // canvas text color applies.
        assertTrue(out.spanStyles.isNotEmpty())
        assertTrue(out.spanStyles.all { it.item.color == Color.Unspecified })
    }

    @Test
    fun emptyCellsRenderAsSpaces() {
        val l = TerminalEmulator.ScreenLine(3)
        // All cells EMPTY (0) — must expand to spaces, not be dropped.
        assertEquals("   ", TerminalLineRender.toAnnotated(l, scheme.defaultFg).text)
    }

    @Test
    fun coloredRunsProduceSpansOnExactRanges() {
        val l = line("abcd")
        val red = TerminalColorMath.packRgb(200, 10, 10)
        l.fgColors[1] = red
        l.fgColors[2] = red
        val out = TerminalLineRender.toAnnotated(l, scheme.defaultFg)
        assertEquals("abcd", out.text)
        val redSpan = out.spanStyles.first { it.item.color == Color(red) }
        assertEquals(1, redSpan.start)
        assertEquals(3, redSpan.end)
    }

    @Test
    fun inverseVideoSwapsFgAndBgWithCanvasFallback() {
        val fgColor = TerminalColorMath.packRgb(10, 20, 30)
        val canvasBg = TerminalColorMath.packRgb(5, 5, 5)
        val l = line("xy", fgFill = fgColor, effects = TerminalCellStyle.INVERSE)
        val out = TerminalLineRender.toAnnotated(
            l, scheme.defaultFg, reverseVideo = false, canvasBg = canvasBg
        )
        val span = out.spanStyles.first()
        // bg was 0 (transparent) → inverse fg falls back to the canvas bg;
        // the cell bg becomes the original fg.
        assertEquals(Color(canvasBg), span.item.color)
        assertEquals(Color(fgColor), span.item.background)
    }

    @Test
    fun screenInverseVideoXorsWithCellInverse() {
        val fgColor = TerminalColorMath.packRgb(10, 20, 30)
        val canvasBg = TerminalColorMath.packRgb(5, 5, 5)
        // Global reverse video + per-cell INVERSE cancel out.
        val l = line("z", fgFill = fgColor, effects = TerminalCellStyle.INVERSE)
        val out = TerminalLineRender.toAnnotated(
            l, scheme.defaultFg, reverseVideo = true, canvasBg = canvasBg
        )
        val span = out.spanStyles.first()
        assertEquals(Color(fgColor), span.item.color)
        assertEquals(Color.Unspecified, span.item.background)
    }

    @Test
    fun dimEffectDarkensForeground() {
        val bright = TerminalColorMath.packRgb(150, 150, 150)
        val l = line("z", fgFill = bright, effects = TerminalCellStyle.DIM)
        val out = TerminalLineRender.toAnnotated(l, scheme.defaultFg)
        val expected = Color(TerminalColorMath.packRgb(100, 100, 100))
        assertEquals(expected, out.spanStyles.first().item.color)
    }

    @Test
    fun invisibleCellsStillOccupyTextButProduceNoStyle() {
        val l = line("ab")
        l.effects[0] = TerminalCellStyle.INVISIBLE
        l.effects[1] = TerminalCellStyle.INVISIBLE
        val out = TerminalLineRender.toAnnotated(l, scheme.defaultFg)
        assertEquals("ab", out.text)
        assertTrue(out.spanStyles.isEmpty())
    }

    @Test
    fun wideCharSpansUseCellColumnIndices() {
        val l = TerminalEmulator.ScreenLine(3)
        l.chars[0] = 'a'.code
        l.chars[1] = 0x1F600 // 😀 — wide AND non-BMP (surrogate pair in UTF-16)
        l.chars[2] = 'b'.code
        for (i in 0 until 3) l.fgColors[i] = scheme.defaultFg
        val red = TerminalColorMath.packRgb(200, 10, 10)
        l.fgColors[2] = red

        val out = TerminalLineRender.toAnnotated(l, scheme.defaultFg)
        assertEquals("a😀b", out.text)
        assertEquals(4, out.text.length)
        val span = out.spanStyles.first { it.item.color == Color(red) }
        // Cell 2 begins at string index 3 (after 'a' + the surrogate pair).
        assertEquals(3, span.start)
        assertEquals(4, span.end)
    }

    @Test
    fun selectionTextHandlesMultiLineAndReversedAnchors() {
        val lines = listOf(
            AnnotatedString("hello world"),
            AnnotatedString("foo   "),
            AnnotatedString("  bar")
        )
        assertEquals("world\nfoo\n  ba", TerminalLineRender.selectionText(lines, 0, 6, 2, 4))
        // Reversed anchor/focus produces the same text.
        assertEquals("world\nfoo\n  ba", TerminalLineRender.selectionText(lines, 2, 4, 0, 6))
        assertEquals("oo", TerminalLineRender.selectionText(lines, 1, 1, 1, 3))
        // Out-of-range values clamp instead of throwing.
        assertEquals(
            "hello world\nfoo\n  bar",
            TerminalLineRender.selectionText(lines, -5, -1, 99, 99)
        )
        assertEquals("", TerminalLineRender.selectionText(emptyList(), 0, 0, 0, 0))
    }

    @Test
    fun transcriptTextTrimsTrailingSpacesPerLine() {
        val lines = listOf(AnnotatedString("a  "), AnnotatedString(""), AnnotatedString("b"))
        assertEquals("a\n\nb", TerminalLineRender.transcriptText(lines))
        assertEquals("", TerminalLineRender.transcriptText(emptyList()))
    }
}
