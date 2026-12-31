package com.openvm

import android.view.KeyEvent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

/** Meta state and key stroke helpers. */

internal fun WaylandActivity.getMetaState(): Int {
    var meta = 0
    if (isCtrlActive) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
    if (isAltActive) meta = meta or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
    if (isShiftActive) meta = meta or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    if (isFnActive) meta = meta or KeyEvent.META_FUNCTION_ON
    return meta
}

internal fun WaylandActivity.sendKeyStroke(keyCode: Int) {
    val scanCode = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> 105
        KeyEvent.KEYCODE_DPAD_UP -> 103
        KeyEvent.KEYCODE_DPAD_DOWN -> 108
        KeyEvent.KEYCODE_DPAD_RIGHT -> 106
        KeyEvent.KEYCODE_ENTER -> 28
        KeyEvent.KEYCODE_ESCAPE -> 1
        KeyEvent.KEYCODE_TAB -> 15
        KeyEvent.KEYCODE_MOVE_HOME -> 102
        KeyEvent.KEYCODE_MOVE_END -> 107
        KeyEvent.KEYCODE_PAGE_UP -> 104
        KeyEvent.KEYCODE_PAGE_DOWN -> 109
        KeyEvent.KEYCODE_INSERT -> 110
        KeyEvent.KEYCODE_FORWARD_DEL -> 111
        KeyEvent.KEYCODE_C -> 46
        KeyEvent.KEYCODE_V -> 47
        KeyEvent.KEYCODE_S -> 31
        else -> 0
    }
    if (scanCode != 0) {
        val isCtrl = isCtrlActive
        val isAlt = isAltActive
        val isShift = isShiftActive

        if (isCtrl) injectKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, 29)
        if (isAlt) injectKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ALT_LEFT, 56)
        if (isShift) injectKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 42)

        injectKeyEvent(KeyEvent.ACTION_DOWN, keyCode, scanCode)
        injectKeyEvent(KeyEvent.ACTION_UP, keyCode, scanCode)

        if (isShift) injectKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 42)
        if (isAlt) injectKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ALT_LEFT, 56)
        if (isCtrl) injectKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 29)
    }
}
