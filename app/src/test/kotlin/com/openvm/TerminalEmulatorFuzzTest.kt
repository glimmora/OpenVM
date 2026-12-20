package com.openvm

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hostile-input fuzz: seeded pseudo-random byte soup, escape-sequence soup,
 * and huge parameter floods must never throw or leave the cursor out of
 * bounds. A parser that can crash on any byte sequence is a bug.
 */
class TerminalEmulatorFuzzTest {

    private fun assertCursorInBounds(e: TerminalEmulator) {
        assertTrue("cursorX=${e.cursorX} out of range", e.cursorX in 0..e.cols)
        assertTrue("cursorY=${e.cursorY} out of range", e.cursorY in 0 until e.rows)
    }

    @Test
    fun randomByteSoupNeverThrows() {
        val random = java.util.Random(0xC0FFEE)
        // Alphabet biased toward escape/CSI/OSC structural bytes and controls.
        val nasty = charArrayOf(
            ' ', ';', ':', '?', '<', '>', '0', '1', '9', '[', ']', 'P', 'm', 'H',
            'J', 'K', 'A', 'B', 'C', 'D', 'r', 'h', 'l', 'q', 'g', 'I', 'Z',
            '\u001B', '\u0007', '\r', '\n', '\t', '\b', '#', '%', '(', ')',
            '7', '8', 'M', 'E', '=', 'N', 'O', 'c', '\\', '$', 'X', 'L', 'T',
            '\u009B', '\u009D', '\u0090', '\u009C', '中', '!'
        )
        val e = TerminalEmulator(rows = 24, cols = 80)
        repeat(2000) {
            val chunk = StringBuilder(512)
            repeat(512) { chunk.append(nasty[random.nextInt(nasty.size)]) }
            try {
                e.write(chunk.toString())
            } catch (t: Throwable) {
                throw AssertionError("crashed on random soup (iteration $it): ${chunk.take(80)}", t)
            }
            assertCursorInBounds(e)
        }
    }

    @Test
    fun randomUnicodeSoupNeverThrows() {
        val random = java.util.Random(42)
        val e = TerminalEmulator(rows = 12, cols = 40)
        repeat(500) {
            val chunk = StringBuilder(256)
            repeat(256) {
                chunk.append(random.nextInt(0x2FFF).toChar()) // controls, CJK, symbols
            }
            e.write(chunk.toString())
            assertCursorInBounds(e)
        }
    }

    @Test
    fun csiFloodWithHugeParametersCompletes() {
        val params = listOf(
            "", "0", "1", "-1", "-3", "999", "65535", "2147483647", "-2147483648",
            "1;1", "0;0", "99;99", "38;2;1;2;3", "38:2:1:2:3", "38;5;300",
            "?25", "?1049", "3;3", "2147483647;2147483647", "1:2:3:4:5"
        )
        val finals = "ABCDEFGHdIJKLMnPSTXZ@gsunmcqrhf"
        val e = TerminalEmulator(rows = 8, cols = 16)
        for (p in params) {
            for (c in finals) {
                e.write("\u001B[$p$c")
                e.write("X")
                assertCursorInBounds(e)
            }
        }
    }

    @Test
    fun endlessCsiParameterBytesAreCapped() {
        val e = TerminalEmulator(rows = 8, cols = 16)
        // 100k parameter bytes between ESC [ and the final byte.
        e.write("\u001B[" + "7".repeat(100_000) + "m")
        e.write("ok") // parser recovered and still prints
        assertTrue(e.getLineText(0).contains("ok"))
    }

    @Test
    fun unterminatedOscThenTerminatorRecovers() {
        val e = TerminalEmulator(rows = 8, cols = 16)
        e.write("\u001B]2;unterminated")
        e.write(" middle text ")
        e.write("\u0007")
        e.write("after")
        assertTrue(e.getLineText(0).contains("after"))
    }

    @Test
    fun truncatedSequencesAtWriteBoundaryAreSafe() {
        val random = java.util.Random(7)
        val e = TerminalEmulator(rows = 8, cols = 16)
        val pieces = listOf("\u001B", "\u001B[", "\u001B[3", "\u001B]0;", "\u001BP", "\u001B#")
        repeat(3000) {
            e.write(pieces[random.nextInt(pieces.size)])
            e.write("z")
            assertCursorInBounds(e)
        }
    }
}
