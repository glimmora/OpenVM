package com.openvm

import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Window focus */

internal fun MainActivity.handleOnWindowFocusChanged(hasFocus: Boolean) {
    callSuperOnWindowFocusChanged(hasFocus)
    if (!hasFocus || !isLateInit_guiContainer()) {
        updatePointerCapture()
        return
    }
    val guiVisible = guiContainer.visibility == View.VISIBLE
    val terminalVisible = isLateInit_terminalView() && terminalView.visibility == View.VISIBLE
    if (guiVisible) {
        // Immersive mode is GUI-only.
        setFullscreen()
        // Immersive/fullscreen focus changes can dismiss PopupWindows — re-show X11 pill.
        if (!isDeXMode()) {
            window.decorView.post {
                if (!isFinishing && !isDestroyed && guiContainer.visibility == View.VISIBLE) {
                    showSoftKeyboardAndKeybar()
                }
            }
        }
    } else if (terminalVisible) {
        // Terminal must keep the status bar visible and accept soft keyboard input.
        resetFullscreen()
        ensureTerminalKeyboardReady()
    }
    updatePointerCapture()
}
