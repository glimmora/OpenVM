package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Edge cases for the xfce4-terminal settings import: XML entity unescaping,
 * malformed input, array-typed xfconf properties, and terminalrc quirks.
 */
class XfceTerminalSettingsParseEdgeTest {

    @Test
    fun malformedXmlYieldsEmptyParsed() {
        val p = XfceTerminalXfconfParser.parse("not xml at all <<<")
        assertNull(p.colorForeground)
        assertNull(p.colorBackground)
        assertNull(p.colorCursor)
        assertNull(p.fontFamily)
        assertNull(p.colorPalette)
        assertFalse(p.cursorBlinks)
        assertEquals(TerminalCursorShape.BLOCK, p.cursorShape)
    }

    @Test
    fun blankXmlYieldsEmptyParsed() {
        val p = XfceTerminalXfconfParser.parse("   \n  ")
        assertNull(p.colorForeground)
        assertTrue(p.rawKeys.isEmpty())
    }

    @Test
    fun ampersandEntityDoesNotDoubleUnescape() {
        // "&amp;lt;" is the escaped form of the literal text "&lt;" — it must
        // NOT unescape further to "<".
        val xml = """
            <channel name="xfce4-terminal" version="1.0">
              <property name="font-name" type="string" value="A&amp;lt;B 12"/>
            </channel>
        """.trimIndent()
        val p = XfceTerminalXfconfParser.parse(xml)
        assertEquals("A&lt;B", p.fontFamily)
        assertEquals(12f, p.fontSizePt!!, 0.01f)
    }

    @Test
    fun plainAmpersandInValueDecodes() {
        val xml = """
            <channel name="xfce4-terminal" version="1.0">
              <property name="font-name" type="string" value="A&amp;B 10"/>
            </channel>
        """.trimIndent()
        assertEquals("A&B", XfceTerminalXfconfParser.parse(xml).fontFamily)
    }

    @Test
    fun arrayPropertyWithoutValueDoesNotCrashOrFakePalette() {
        // xfconf stores some values as nested arrays (no value="" attribute).
        val xml = """
            <channel name="xfce4-terminal" version="1.0">
              <property name="color-palette" type="array">
                <property name="color0" type="string" value="#101010"/>
              </property>
            </channel>
        """.trimIndent()
        val p = XfceTerminalXfconfParser.parse(xml)
        assertNull(p.colorPalette)
        assertNull(p.colorBackground)
    }

    @Test
    fun paletteAndCursorViaXfconf() {
        val palette = (0 until 16).joinToString(";") { "#${"%02x".format(it * 15)}0000" }
        val xml = """
            <channel name="xfce4-terminal" version="1.0">
              <property name="color-foreground" type="string" value="#eeeeee"/>
              <property name="color-background" type="string" value="#111111"/>
              <property name="color-cursor" type="string" value="#ff0000"/>
              <property name="color-palette" type="string" value="$palette"/>
              <property name="misc-cursor-blinks" type="bool" value="false"/>
              <property name="misc-cursor-shape" type="string" value="TERMINAL_CURSOR_SHAPE_IBEAM"/>
            </channel>
        """.trimIndent()
        val p = XfceTerminalXfconfParser.parse(xml)
        assertNotNull(p.colorPalette)
        assertEquals(16, p.colorPalette!!.size)
        assertEquals(TerminalColorMath.parseHexRgb("#0f0000"), p.colorPalette!![1])
        assertFalse(p.cursorBlinks)
        assertEquals(TerminalCursorShape.BAR, p.cursorShape)
        assertEquals(TerminalColorMath.parseHexRgb("#111111"), p.colorBackground)
    }

    @Test
    fun rcParserHandlesCrlfAndLaterDuplicateWins() {
        val text = "[Configuration]\r\nColorForeground=#abcdef\r\nColorForeground=#123456\r\n"
        val p = XfceTerminalRcParser.parse(text)
        assertEquals(TerminalColorMath.parseHexRgb("#123456"), p.colorForeground)
    }

    @Test
    fun rcParserScrollingLines() {
        assertEquals(512, XfceTerminalRcParser.parse("ScrollingLines=512").scrollingLines)
        assertNull(XfceTerminalRcParser.parse("ScrollingLines=abc").scrollingLines)
        assertNull(XfceTerminalRcParser.parse("[Configuration]").scrollingLines)
    }

    @Test
    fun rcParserCursorShapeAndBlinks() {
        val p = XfceTerminalRcParser.parse(
            "MiscCursorShape=TERMINAL_CURSOR_SHAPE_UNDERLINE\n" +
                "MiscCursorBlinks=TRUE\n"
        )
        assertEquals(TerminalCursorShape.UNDERLINE, p.cursorShape)
        assertTrue(p.cursorBlinks)
        // Default when keys absent.
        val d = XfceTerminalRcParser.parse("ColorBackground=#000000")
        assertEquals(TerminalCursorShape.BLOCK, d.cursorShape)
        assertFalse(d.cursorBlinks)
    }

    @Test
    fun rcParserPartialPaletteIsRejectedEntirely() {
        // 15 valid colors + one garbage entry → whole palette null (no partial state).
        val fifteen = (0 until 15).joinToString(";") { "#101010" }
        assertNull(XfceTerminalRcParser.parsePalette("$fifteen;notacolor"))
        assertNull(XfceTerminalRcParser.parsePalette("$fifteen"))
        assertNotNull(XfceTerminalRcParser.parsePalette("$fifteen;#ffffff"))
    }

    @Test
    fun fontNameWithoutSizeKeepsWholeString() {
        // A family whose last token is not a number keeps everything as the name.
        val (family, size) = XfceTerminalRcParser.parseFontName("Fira Code Retina")
        assertEquals("Fira Code Retina", family)
        assertNull(size)
        // Single token with a number is a family, not a size.
        val (solo, size2) = XfceTerminalRcParser.parseFontName("12")
        assertEquals("12", solo)
        assertNull(size2)
        assertNull(XfceTerminalRcParser.parseFontName(null).first)
    }
}
