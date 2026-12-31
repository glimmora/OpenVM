package com.openvm

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Full xterm/VT key matrix for [TerminalKeyHandler.sequenceFor] and
 * [TerminalKeyHandler.extraKeyName] — navigation keys, F1–F12, modifier forms,
 * and the numpad-Enter application-keypad mapping consumed by
 * [TerminalImeEditText.handleHardwareKey].
 */
class TerminalKeySequenceMatrixTest {

    private fun seq(
        keyCode: Int,
        modifiers: Int = 0,
        applicationCursor: Boolean = false,
        applicationKeypad: Boolean = false
    ): String? = TerminalKeyHandler.sequenceFor(keyCode, modifiers, applicationCursor, applicationKeypad)

    @Test
    fun arrows_useCsiNormally_andSs3InApplicationCursorMode() {
        assertEquals("\u001B[A", seq(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals("\u001B[B", seq(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals("\u001B[C", seq(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("\u001B[D", seq(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals("\u001BOA", seq(KeyEvent.KEYCODE_DPAD_UP, applicationCursor = true))
        assertEquals("\u001BOB", seq(KeyEvent.KEYCODE_DPAD_DOWN, applicationCursor = true))
        assertEquals("\u001BOC", seq(KeyEvent.KEYCODE_DPAD_RIGHT, applicationCursor = true))
        assertEquals("\u001BOD", seq(KeyEvent.KEYCODE_DPAD_LEFT, applicationCursor = true))
    }

    @Test
    fun arrowModifiersUseXtermParameterForm() {
        // Parameter = 1 + modifier bits: shift=1→2, alt=2→3, ctrl=4→5.
        assertEquals("\u001B[1;2A", seq(KeyEvent.KEYCODE_DPAD_UP, TerminalKeyHandler.MOD_SHIFT))
        assertEquals("\u001B[1;3A", seq(KeyEvent.KEYCODE_DPAD_UP, TerminalKeyHandler.MOD_ALT))
        assertEquals("\u001B[1;5C", seq(KeyEvent.KEYCODE_DPAD_RIGHT, TerminalKeyHandler.MOD_CTRL))
        assertEquals(
            "\u001B[1;6D",
            seq(
                KeyEvent.KEYCODE_DPAD_LEFT,
                TerminalKeyHandler.MOD_SHIFT or TerminalKeyHandler.MOD_CTRL
            )
        )
        // xterm ignores application-cursor once a modifier is present.
        assertEquals(
            "\u001B[1;5A",
            seq(KeyEvent.KEYCODE_DPAD_UP, TerminalKeyHandler.MOD_CTRL, applicationCursor = true)
        )
    }

    @Test
    fun homeEndUseCsiOrSs3_andModifiedForm() {
        assertEquals("\u001B[H", seq(KeyEvent.KEYCODE_MOVE_HOME))
        assertEquals("\u001B[F", seq(KeyEvent.KEYCODE_MOVE_END))
        assertEquals("\u001BOH", seq(KeyEvent.KEYCODE_MOVE_HOME, applicationCursor = true))
        assertEquals("\u001BOF", seq(KeyEvent.KEYCODE_MOVE_END, applicationCursor = true))
        assertEquals("\u001B[1;5H", seq(KeyEvent.KEYCODE_MOVE_HOME, TerminalKeyHandler.MOD_CTRL))
        assertEquals("\u001B[1;2F", seq(KeyEvent.KEYCODE_MOVE_END, TerminalKeyHandler.MOD_SHIFT))
    }

    @Test
    fun tildeKeys_andModifierForms() {
        assertEquals("\u001B[5~", seq(KeyEvent.KEYCODE_PAGE_UP))
        assertEquals("\u001B[6~", seq(KeyEvent.KEYCODE_PAGE_DOWN))
        assertEquals("\u001B[2~", seq(KeyEvent.KEYCODE_INSERT))
        assertEquals("\u001B[3~", seq(KeyEvent.KEYCODE_FORWARD_DEL))
        assertEquals("\u001B[5;5~", seq(KeyEvent.KEYCODE_PAGE_UP, TerminalKeyHandler.MOD_CTRL))
        assertEquals("\u001B[6;2~", seq(KeyEvent.KEYCODE_PAGE_DOWN, TerminalKeyHandler.MOD_SHIFT))
        assertEquals("\u001B[3;3~", seq(KeyEvent.KEYCODE_FORWARD_DEL, TerminalKeyHandler.MOD_ALT))
    }

    @Test
    fun functionKeys_useSs3ForF1toF4_andTildeForF5plus() {
        assertEquals("\u001BOP", seq(KeyEvent.KEYCODE_F1))
        assertEquals("\u001BOQ", seq(KeyEvent.KEYCODE_F2))
        assertEquals("\u001BOR", seq(KeyEvent.KEYCODE_F3))
        assertEquals("\u001BOS", seq(KeyEvent.KEYCODE_F4))
        assertEquals("\u001B[15~", seq(KeyEvent.KEYCODE_F5))
        assertEquals("\u001B[17~", seq(KeyEvent.KEYCODE_F6))
        assertEquals("\u001B[18~", seq(KeyEvent.KEYCODE_F7))
        assertEquals("\u001B[19~", seq(KeyEvent.KEYCODE_F8))
        assertEquals("\u001B[20~", seq(KeyEvent.KEYCODE_F9))
        assertEquals("\u001B[21~", seq(KeyEvent.KEYCODE_F10))
        assertEquals("\u001B[23~", seq(KeyEvent.KEYCODE_F11))
        assertEquals("\u001B[24~", seq(KeyEvent.KEYCODE_F12))
        // Modified F-keys collapse to the CSI ~ form (xterm).
        assertEquals("\u001B[11;5~", seq(KeyEvent.KEYCODE_F1, TerminalKeyHandler.MOD_CTRL))
        assertEquals("\u001B[12;3~", seq(KeyEvent.KEYCODE_F2, TerminalKeyHandler.MOD_ALT))
        assertEquals("\u001B[15;2~", seq(KeyEvent.KEYCODE_F5, TerminalKeyHandler.MOD_SHIFT))
    }

    @Test
    fun tabAndEscape() {
        assertEquals("\t", seq(KeyEvent.KEYCODE_TAB))
        assertEquals("\u001B[Z", seq(KeyEvent.KEYCODE_TAB, TerminalKeyHandler.MOD_SHIFT))
        assertEquals("\u001B", seq(KeyEvent.KEYCODE_ESCAPE))
    }

    @Test
    fun numpadEnterFollowsApplicationKeypadMode() {
        assertEquals("\r", seq(KeyEvent.KEYCODE_NUMPAD_ENTER, applicationKeypad = false))
        assertEquals("\u001BOM", seq(KeyEvent.KEYCODE_NUMPAD_ENTER, applicationKeypad = true))
    }

    @Test
    fun keysOutsideTheMapReturnNull() {
        assertNull(seq(KeyEvent.KEYCODE_A))
        assertNull(seq(KeyEvent.KEYCODE_SPACE))
        assertNull(seq(KeyEvent.KEYCODE_ENTER))
        assertNull(seq(0))
    }

    @Test
    fun extraKeyNameCoversNavigationAndFunctionKeys() {
        assertEquals("\r", TerminalKeyHandler.extraKeyName("ENTER", false))
        assertEquals("\t", TerminalKeyHandler.extraKeyName("TAB", false))
        assertEquals("\u001B", TerminalKeyHandler.extraKeyName("ESC", false))
        assertEquals("\u001B[5~", TerminalKeyHandler.extraKeyName("PGUP", false))
        assertEquals("\u001B[6~", TerminalKeyHandler.extraKeyName("PGDN", false))
        assertEquals("\u001B[2~", TerminalKeyHandler.extraKeyName("INS", false))
        assertEquals("\u001B[3~", TerminalKeyHandler.extraKeyName("DEL", false))
        assertEquals("\u001B[H", TerminalKeyHandler.extraKeyName("HOME", false))
        assertEquals("\u001BOH", TerminalKeyHandler.extraKeyName("HOME", true))
        assertEquals("\u001B[F", TerminalKeyHandler.extraKeyName("END", false))
        assertEquals("\u001BOF", TerminalKeyHandler.extraKeyName("END", true))
        assertEquals("\u001B[15~", TerminalKeyHandler.extraKeyName("F5", false))
        assertEquals("\u001B[24~", TerminalKeyHandler.extraKeyName("F12", false))
        // Case-insensitive lookup.
        assertEquals("\u001B[A", TerminalKeyHandler.extraKeyName("up", false))
        assertNull(TerminalKeyHandler.extraKeyName("NOPE", false))
    }

    @Test
    fun wrapPasteNormalizesNewlinesAndOptionallyBrackets() {
        assertEquals("a\rb\rc", TerminalKeyHandler.wrapPaste("a\r\nb\nc", false))
        assertEquals("\u001B[200~a\rb\u001B[201~", TerminalKeyHandler.wrapPaste("a\r\nb", true))
        // Brackets are unconditional for a bracketed paste; callers skip empty
        // clipboards before calling (TerminalClipboard.pastePayload).
        assertEquals("\u001B[200~\u001B[201~", TerminalKeyHandler.wrapPaste("", true))
        assertEquals("", TerminalKeyHandler.wrapPaste("", false))
    }
}
