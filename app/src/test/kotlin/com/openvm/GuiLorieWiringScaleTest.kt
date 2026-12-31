package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Surface → X11 coordinate scale contract for the Lorie wiring.
 *
 * LorieView reports (0, 0, 0, 0) from surfaceDestroyed() and may report a
 * zero-sized surface before the first layout pass. The unguarded division
 * used to poison [com.openvm.MainActivity.guiScaleX]/[guiScaleY] with NaN
 * (0/0) or Infinity (n/0), turning every subsequent touch coordinate into
 * NaN before it reached the X server.
 */
class GuiLorieWiringScaleTest {

    @Test
    fun validBoundsProducePositiveScale() {
        val scale = GuiLorieWiring.surfaceScaleOrNull(1080, 2400, 1440, 3200)
        assertNotNull(scale)
        assertEquals(1440f / 1080f, scale!!.first, 1e-6f)
        assertEquals(3200f / 2400f, scale.second, 1e-6f)
    }

    @Test
    fun identityScaleWhenSurfaceMatchesScreen() {
        val scale = GuiLorieWiring.surfaceScaleOrNull(1080, 2340, 1080, 2340)
        assertNotNull(scale)
        assertEquals(1.0f, scale!!.first, 1e-6f)
        assertEquals(1.0f, scale.second, 1e-6f)
    }

    @Test
    fun scaledFramebufferProducesFractionalScale() {
        // Lorie "scaled" 200%: X11 screen is half the surface size.
        val scale = GuiLorieWiring.surfaceScaleOrNull(1080, 2400, 540, 1200)
        assertNotNull(scale)
        assertEquals(0.5f, scale!!.first, 1e-6f)
        assertEquals(0.5f, scale.second, 1e-6f)
    }

    @Test
    fun surfaceDestroyCallbackIsRejectedInsteadOfNaN() {
        // LorieView.surfaceDestroyed() invokes changed(0, 0, 0, 0).
        assertNull(GuiLorieWiring.surfaceScaleOrNull(0, 0, 0, 0))
    }

    @Test
    fun zeroSurfaceDimensionIsRejectedNotInfinity() {
        // n/0 would be +Infinity on the JVM — must be rejected.
        assertNull(GuiLorieWiring.surfaceScaleOrNull(0, 2400, 1080, 2400))
        assertNull(GuiLorieWiring.surfaceScaleOrNull(1080, 0, 1080, 2400))
    }

    @Test
    fun zeroScreenDimensionIsRejectedNotZero() {
        // 0/n would silently collapse all coordinates to 0.
        assertNull(GuiLorieWiring.surfaceScaleOrNull(1080, 2400, 0, 2400))
        assertNull(GuiLorieWiring.surfaceScaleOrNull(1080, 2400, 1080, 0))
    }

    @Test
    fun negativeDimensionsAreRejected() {
        assertNull(GuiLorieWiring.surfaceScaleOrNull(-1080, 2400, 1080, 2400))
        assertNull(GuiLorieWiring.surfaceScaleOrNull(1080, -2400, 1080, 2400))
        assertNull(GuiLorieWiring.surfaceScaleOrNull(1080, 2400, -1080, 2400))
        assertNull(GuiLorieWiring.surfaceScaleOrNull(1080, 2400, 1080, -2400))
    }
}
