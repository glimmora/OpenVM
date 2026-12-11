package com.openvm

import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

/** Synthetic mouse event builder for trackpad/touch. */

internal fun WaylandActivity.obtainMouseEvent(
    downTime: Long,
    eventTime: Long,
    action: Int,
    x: Float,
    y: Float,
    buttonState: Int
): MotionEvent {
    val properties = arrayOf(MotionEvent.PointerProperties().apply {
        id = 0
        toolType = MotionEvent.TOOL_TYPE_MOUSE
    })
    val coords = arrayOf(MotionEvent.PointerCoords().apply {
        this.x = x
        this.y = y
    })
    return MotionEvent.obtain(
        downTime,
        eventTime,
        action,
        1,
        properties,
        coords,
        0,
        buttonState,
        1.0f,
        1.0f,
        0,
        0,
        InputDevice.SOURCE_MOUSE,
        0
    )
}
