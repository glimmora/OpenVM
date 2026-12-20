package com.openvm

import androidx.compose.ui.text.AnnotatedString
import com.openvm.ui.components.glyphCellWidth
import com.openvm.ui.components.glyphDrawTransform
import com.openvm.ui.components.scrollStepsFromDrag
import com.openvm.ui.components.zoomFontSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Gesture math and hit-test bounds for the terminal surface: drag→scroll-step
 * accumulation, pinch font zoom clamps, glyph cell mapping (narrow / wide /
 * zero-width), and zero-size layout guards (no divide-by-zero).
 */
class TerminalTouchAndHitBoundsTest {

    @Test
    fun scrollStepsCarryRemainderAcrossFrames() {
        val (steps1, rem1) = scrollStepsFromDrag(accumDy = 25f, stepPx = 10f)
        assertEquals(2, steps1)
        assertEquals(5f, rem1, 0.01f)
        // Next frame continues from the carried remainder.
        val (steps2, rem2) = scrollStepsFromDrag(accumDy = rem1 + 6f, stepPx = 10f)
        assertEquals(1, steps2)
        assertEquals(1f, rem2, 0.01f)
    }

    @Test
    fun scrollStepsNegativeDragScrollsDown() {
        val (steps, rem) = scrollStepsFromDrag(accumDy = -105f, stepPx = 10f)
        assertEquals(-10, steps)
        assertEquals(-5f, rem, 0.01f)
    }

    @Test
    fun scrollStepsSmallStepTerminates() {
        val (steps, _) = scrollStepsFromDrag(accumDy = 100f, stepPx = 1f)
        assertEquals(100, steps)
        val (zero, keep) = scrollStepsFromDrag(accumDy = 0f, stepPx = 10f)
        assertEquals(0, zero)
        assertEquals(0f, keep, 0.01f)
    }

    @Test
    fun zoomFontSizeClampsAtBounds() {
        assertEquals(4f, zoomFontSize(6f, 0.5f), 0.001f)
        assertEquals(30f, zoomFontSize(20f, 2f), 0.001f)
        // Already at the floor / ceiling stays pinned.
        assertEquals(4f, zoomFontSize(4f, 0.9f), 0.001f)
        assertEquals(30f, zoomFontSize(30f, 1.2f), 0.001f)
        // Identity zoom is a no-op for any in-range size.
        assertEquals(12f, zoomFontSize(12f, 1f), 0.001f)
    }

    @Test
    fun glyphTransformGuardsZeroSizedLayouts() {
        val zeroSlot = glyphDrawTransform(glyphWidthPx = 12f, cellWidthPx = 0f, cells = 1)
        assertEquals(0f, zeroSlot.offsetX, 0.001f)
        assertEquals(1f, zeroSlot.scaleX, 0.001f)

        val zeroGlyph = glyphDrawTransform(glyphWidthPx = 0f, cellWidthPx = 10f, cells = 1)
        assertEquals(0f, zeroGlyph.offsetX, 0.001f)
        assertEquals(1f, zeroGlyph.scaleX, 0.001f)

        // cells=0 coerces to a single cell instead of collapsing the slot to 0.
        val zeroCells = glyphDrawTransform(glyphWidthPx = 10f, cellWidthPx = 10f, cells = 0)
        assertEquals(0f, zeroCells.offsetX, 0.001f)
        assertEquals(1f, zeroCells.scaleX, 0.001f)
    }

    @Test
    fun glyphCellWidthMapsNarrowWideAndZeroWidth() {
        assertEquals(1, glyphCellWidth('a'.code))
        assertEquals(2, glyphCellWidth(0x4E00)) // CJK 中
        assertEquals(2, glyphCellWidth(0x1F600)) // emoji 😀
        assertEquals(0, glyphCellWidth(0x200B)) // zero-width space
        assertEquals(1, glyphCellWidth(' '.code))
        assertEquals(0, glyphCellWidth(0)) // EMPTY / control
    }

    @Test
    fun hitLineColGuardsZeroSizes() {
        assertNull(
            TerminalSelectionOps.hitLineCol(
                posX = 5f, posY = 5f, cellW = 0f, cellH = 10f,
                firstVisibleLine = 0, firstLinePixelOffset = 0f, originX = 0f, lineCount = 10
            )
        )
        assertNull(
            TerminalSelectionOps.hitLineCol(
                posX = 5f, posY = 5f, cellW = 10f, cellH = 0f,
                firstVisibleLine = 0, firstLinePixelOffset = 0f, originX = 0f, lineCount = 10
            )
        )
        assertNull(
            TerminalSelectionOps.hitLineCol(
                posX = 5f, posY = 5f, cellW = 10f, cellH = 10f,
                firstVisibleLine = 0, firstLinePixelOffset = 0f, originX = 0f, lineCount = 0
            )
        )
    }

    @Test
    fun hitLineColMapsScrolledViewportAndPixelOffset() {
        val hit = TerminalSelectionOps.hitLineCol(
            posX = 25f, posY = 15f, cellW = 10f, cellH = 10f,
            firstVisibleLine = 4, firstLinePixelOffset = 5f, originX = 0f, lineCount = 100
        )
        assertNotNull(hit)
        // line = firstVisible + (posY + firstLinePixelOffset) / cellH = 4 + 2
        assertEquals(6, hit!!.first)
        assertEquals(2, hit.second)
    }

    @Test
    fun hitLineColRejectsPositionsPastTheEnd() {
        assertNull(
            TerminalSelectionOps.hitLineCol(
                posX = 0f, posY = 95f, cellW = 10f, cellH = 10f,
                firstVisibleLine = 95, firstLinePixelOffset = 0f, originX = 0f, lineCount = 100
            )
        )
        // Left of the grid origin clamps to column 0 (still a valid hit).
        val left = TerminalSelectionOps.hitLineCol(
            posX = -50f, posY = 0f, cellW = 10f, cellH = 10f,
            firstVisibleLine = 0, firstLinePixelOffset = 0f, originX = 20f, lineCount = 10
        )
        assertNotNull(left)
        assertEquals(0, left!!.second)
    }

    @Test
    fun paintWindowHandlesEmptyAndDegenerateSizes() {
        val empty = computeTerminalPaintWindow(
            lines = emptyList(),
            committedRows = 0,
            committedCols = 0,
            cursorX = 0,
            cursorLine = 0,
            isAlternateBuffer = false,
            fittedRows = 0
        )
        assertEquals(0, empty.paintLines.size)
        assertEquals(1, empty.screenRows)
        assertEquals(0, empty.paintCursorX)
        assertEquals(0, empty.paintCursorY)
        assertFalse(empty.tuiMode)
    }

    @Test
    fun paintWindowClampsCursorIntoLiveScreen() {
        // Cursor line beyond the live screen (stale frame after resize) must clamp.
        val lines = List(3) { AnnotatedString("row$it") }
        val paint = computeTerminalPaintWindow(
            lines = lines,
            committedRows = 3,
            committedCols = 8,
            cursorX = 99,
            cursorLine = 99,
            isAlternateBuffer = false,
            fittedRows = 3
        )
        assertEquals(3, paint.paintLines.size)
        assertEquals(7, paint.paintCursorX)
        assertEquals(2, paint.paintCursorY)
    }
}
