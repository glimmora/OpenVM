package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pill geometry helpers for the Wayland edge pill overlay.
 */
class WaylandPillGeometryTest {

    @Test
    fun clampsFractionalYIntoScreenBounds() {
        // Saved ratio 0.5 on a 1000px screen with a 64px pill.
        assertEquals(500, clampPillY(0.5f, screenH = 1000, pillH = 64))
        // Out-of-range ratios clamp to the edges.
        assertEquals(0, clampPillY(-0.5f, screenH = 1000, pillH = 64))
        assertEquals(936, clampPillY(2.0f, screenH = 1000, pillH = 64))
    }

    @Test
    fun neverThrowsWhenScreenIsSmallerThanPill() {
        // Tiny multi-window / not-yet-laid-out decor: coerceIn(0, negative)
        // would throw IllegalArgumentException — regression for showPillPopup.
        assertEquals(0, clampPillY(0.5f, screenH = 40, pillH = 96))
        assertEquals(0, clampPillY(0.5f, screenH = 0, pillH = 96))
        assertEquals(0, clampPillY(2.0f, screenH = 40, pillH = 96))
    }

    @Test
    fun defaultCenterRatioStaysInsideAfterClamp() {
        // showPillPopup centers the pill by default: 0.5 - (h/2/H).
        val screenH = 1280
        val pillH = 96
        val defaultYr = 0.5f - (pillH.toFloat() / 2f / screenH)
        assertEquals((defaultYr * screenH).toInt(), clampPillY(defaultYr, screenH, pillH))
    }
}
