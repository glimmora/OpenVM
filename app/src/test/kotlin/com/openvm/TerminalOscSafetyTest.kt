package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSC robustness: BEL vs ST termination, oversized / unterminated payloads,
 * palette set+query, OSC 7 cwd parsing, and ignored-but-safe OSC 52.
 */
class TerminalOscSafetyTest {

    private fun emu(rows: Int = 4, cols: Int = 16) = TerminalEmulator(rows = rows, cols = cols)

    private fun line(e: TerminalEmulator, row: Int) = e.getLineText(row).trimEnd()

    @Test
    fun titleViaBelAndStTermination() {
        val e = emu()
        e.write("\u001B]0;Tab One\u0007")
        assertEquals("Tab One", e.windowTitle)
        e.write("\u001B]2;Tab Two\u001B\\")
        assertEquals("Tab Two", e.windowTitle)
    }

    @Test
    fun titleIsTrimmedAndCapped() {
        val e = emu()
        e.write("\u001B]2;  padded title  \u0007")
        assertEquals("padded title", e.windowTitle)
        e.write("\u001B]2;" + "A".repeat(500) + "\u0007")
        assertEquals(200, e.windowTitle.length)
    }

    @Test
    fun oversizedOscPayloadIsCappedAndParserRecovers() {
        val e = emu()
        // 50k payload bytes far past MAX_OSC_LENGTH — buffer stays bounded.
        e.write("\u001B]2;" + "B".repeat(50_000) + "\u0007")
        assertEquals(200, e.windowTitle.length)
        e.write("after")
        assertEquals("after", line(e, 0))
    }

    @Test
    fun unterminatedOscKeepsEatingUntilTerminatorThenResumes() {
        val e = emu()
        e.write("\u001B]2;pending")
        e.write(" eaten ")
        e.write("\u0007")
        assertEquals("pending eaten", e.windowTitle)
        e.write("tail")
        assertEquals("tail", line(e, 0))
    }

    @Test
    fun oscEscFollowedByNonStStaysInOsc() {
        val e = emu()
        e.write("\u001B]2;ti\u001B[\u0007") // ESC [ inside OSC is payload, not ST
        assertEquals("ti[", e.windowTitle)
        e.write("ok")
        assertEquals("ok", line(e, 0))
    }

    @Test
    fun osc4SetsMultiplePaletteEntriesInOnePayload() {
        val e = emu()
        e.write("\u001B]4;1;#ff0000;2;#00ff00\u0007")
        assertEquals(TerminalColorMath.parseHexRgb("#ff0000"), e.colorScheme.color(1))
        assertEquals(TerminalColorMath.parseHexRgb("#00ff00"), e.colorScheme.color(2))
    }

    @Test
    fun osc4QueryRepliesForExtendedIndexes() {
        val e = emu()
        val replies = mutableListOf<String>()
        e.onResponse = { replies.add(it) }
        e.write("\u001B]4;196;?\u0007")
        val expected = TerminalOscColor.oscReply("4", "196;${TerminalOscColor.rgbColonSpec(TerminalPalette.get256Color(196, e.colorScheme))}")
        assertTrue(replies.contains(expected))
    }

    @Test
    fun osc10And11QueriesReportThemeColors() {
        val e = emu()
        val replies = mutableListOf<String>()
        e.onResponse = { replies.add(it) }
        e.write("\u001B]10;?\u001B\\")
        e.write("\u001B]11;?\u001B\\")
        assertTrue(replies.contains(TerminalOscColor.oscReply("10", TerminalOscColor.rgbColonSpec(e.colorScheme.defaultFg))))
        assertTrue(replies.contains(TerminalOscColor.oscReply("11", TerminalOscColor.rgbColonSpec(e.colorScheme.defaultBg))))
    }

    @Test
    fun osc7CwdParsingVariants() {
        val e = emu()
        e.write("\u001B]7;file://host/home/user/proj\u0007")
        assertEquals("/home/user/proj", e.remoteCwd)
        e.write("\u001B]7;file:///Users/me/code\u0007")
        assertEquals("/Users/me/code", e.remoteCwd)
        e.write("\u001B]7;/plain/path\u0007")
        assertEquals("/plain/path", e.remoteCwd)
        e.write("\u001B]7;file://host/my%20dir\u0007")
        assertEquals("/my dir", e.remoteCwd)
        // Non-path payloads are ignored, previous value kept.
        e.write("\u001B]7;garbage\u0007")
        assertEquals("/my dir", e.remoteCwd)
        e.write("\u001B]7;\u0007")
        assertEquals("/my dir", e.remoteCwd)
    }

    @Test
    fun osc52ClipboardIsIgnoredSafely() {
        val e = emu()
        e.write("\u001B]52;c;SGVsbG8gd29ybGQ=\u0007")
        e.write("ok")
        assertEquals("ok", line(e, 0)) // parser recovered, nothing pasted into the grid
    }

    @Test
    fun unknownOscCodeIsIgnoredSafely() {
        val e = emu()
        // OSC 133 (shell integration prompts) and OSC 8 hyperlinks — the
        // sequences are ignored and only the visible text between them prints.
        e.write("\u001B]133;A\u0007")
        e.write("\u001B]8;;https://example.com\u001B\\link\u001B]8;;\u001B\\")
        e.write("ok")
        assertEquals("linkok", line(e, 0))
    }
}
