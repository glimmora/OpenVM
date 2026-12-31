package com.openvm

import com.openvm.ui.components.RAM_HISTORY_MAX_POINTS
import com.openvm.ui.components.appendRamHistorySample
import com.openvm.ui.components.formatStorageUsedCompact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Card stats helper edge cases: negative storage values clamp to zero, huge
 * values stay readable, and the RAM history honors custom maxPoints bounds.
 */
class ContainerCardStatsHelpersEdgeTest {

    @Test
    fun formatStorageUsedCompactClampsNegativeValuesToZero() {
        assertEquals("0MB", formatStorageUsedCompact(-1))
        assertEquals("0MB", formatStorageUsedCompact(Int.MIN_VALUE))
    }

    @Test
    fun formatStorageUsedCompactHandlesHugeValuesWithoutDecimalsNoise() {
        assertEquals("10GB", formatStorageUsedCompact(10 * 1024))
        assertEquals("1.1GB", formatStorageUsedCompact(1127))
    }

    @Test
    fun appendRamHistorySampleHonorsCustomMaxPoints() {
        assertEquals(listOf(3, 4), appendRamHistorySample(listOf(1, 2, 3), 4, maxPoints = 2))
        // maxPoints below 1 degrades to keeping a single sample, never empty.
        assertEquals(listOf(9), appendRamHistorySample(listOf(1, 2, 3), 9, maxPoints = 0))
        assertEquals(listOf(9), appendRamHistorySample(listOf(1, 2, 3), 9, maxPoints = -5))
    }

    @Test
    fun appendRamHistorySampleKeepsTheDefaultWindowSize() {
        val samples = (1..RAM_HISTORY_MAX_POINTS).map { it * 10 }
        val grown = appendRamHistorySample(samples, 999)
        assertEquals(RAM_HISTORY_MAX_POINTS, grown.size)
        assertEquals(999, grown.last())
        assertEquals("oldest sample dropped", 20, grown.first())
        assertTrue("history only clears on idle samples", grown.contains(100))
    }
}
