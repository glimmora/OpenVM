package com.openvm

class KeyboardAccessibilityService {
    external fun nativeOnKeyEvent(action: Int, keyCode: Int, scanCode: Int, eventTimeMs: Long): Boolean
}
