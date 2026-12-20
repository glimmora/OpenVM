package com.openvm

import com.openvm.gui.computeSessionResolution
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Custom-resolution sanitization: `res_width` / `res_height` are restored
 * verbatim from container backup JSON, so corrupt values must never reach the
 * X server / guest resize helper as "0x720" or "-5x720".
 */
class GuiSessionResolutionValidationTest {

    @Test
    fun validCustomResolutionPassesThroughUnchanged() {
        assertEquals(
            "1600x900",
            computeSessionResolution(autoRes = false, screenWidthPx = 1080, screenHeightPx = 2400,
                scalePct = 100, customWidth = 1600, customHeight = 900)
        )
        assertEquals(
            "2560x1440",
            computeSessionResolution(autoRes = false, screenWidthPx = 1080, screenHeightPx = 2400,
                scalePct = 100, customWidth = 2560, customHeight = 1440)
        )
    }

    @Test
    fun zeroWidthFallsBackToDefault() {
        assertEquals(
            "1280x720",
            computeSessionResolution(autoRes = false, screenWidthPx = 1080, screenHeightPx = 2400,
                scalePct = 100, customWidth = 0, customHeight = 720)
        )
    }

    @Test
    fun zeroHeightFallsBackToDefault() {
        assertEquals(
            "1600x720",
            computeSessionResolution(autoRes = false, screenWidthPx = 1080, screenHeightPx = 2400,
                scalePct = 100, customWidth = 1600, customHeight = 0)
        )
    }

    @Test
    fun negativeDimensionsFallBackToDefaults() {
        assertEquals(
            "1280x720",
            computeSessionResolution(autoRes = false, screenWidthPx = 1080, screenHeightPx = 2400,
                scalePct = 100, customWidth = -5, customHeight = -1)
        )
    }

    @Test
    fun bothCorruptDimensionsRestoreFullDefaultPair() {
        assertEquals(
            "1280x720",
            computeSessionResolution(autoRes = false, screenWidthPx = 1080, screenHeightPx = 2400,
                scalePct = 100, customWidth = 0, customHeight = 0)
        )
    }

    @Test
    fun autoModeStillCapsAt1080pAndAppliesScale() {
        assertEquals(
            "1920x1080",
            computeSessionResolution(true, 1080, 1920, 50)
        )
        assertEquals(
            "540x960",
            computeSessionResolution(true, 1080, 1920, 200)
        )
        // scalePct 0 must not divide by zero — clamped to 0.01 factor.
        assertEquals(
            "1920x1080",
            computeSessionResolution(true, 1080, 1920, 0)
        )
    }
}
