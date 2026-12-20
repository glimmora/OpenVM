package com.openvm

import androidx.compose.ui.unit.dp
import com.openvm.ui.components.containerGridColumns
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Responsive big-screen thresholds for the environments grid
 * ([ContainerCardsGrid]): phones get one column, tablets / landscape /
 * DeX / external displays get 2–4 columns. Boundaries are inclusive
 * (>= 560 / 840 / 1120 dp) so a tablet split-screen at exactly 560dp
 * still earns the second column.
 */
class ContainerGridColumnsTest {

    @Test
    fun narrowPhonesStaySingleColumn() {
        assertEquals(1, containerGridColumns(0.dp))
        assertEquals(1, containerGridColumns(320.dp))
        assertEquals(1, containerGridColumns(559.dp))
    }

    @Test
    fun twoColumnsStartAt560Dp() {
        assertEquals(2, containerGridColumns(560.dp))
        assertEquals(2, containerGridColumns(719.dp))
    }

    @Test
    fun threeColumnsStartAt840Dp() {
        assertEquals(3, containerGridColumns(840.dp))
        assertEquals(3, containerGridColumns(1119.dp))
    }

    @Test
    fun fourColumnsStartAt1120Dp() {
        assertEquals(4, containerGridColumns(1120.dp))
        assertEquals(4, containerGridColumns(1920.dp))
    }
}
