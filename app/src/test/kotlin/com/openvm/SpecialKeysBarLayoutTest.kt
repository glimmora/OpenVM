package com.openvm

import androidx.compose.ui.unit.dp
import com.openvm.ui.components.PREF_SPECIAL_KEYS_BAR_ROWS
import com.openvm.ui.components.specialKeysBarHeightDp
import com.openvm.ui.components.specialKeysBarRows
import com.openvm.ui.components.specialKeyRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shortcut bar layout (Settings → Keyboard → Shortcut bar rows): the default
 * stays the classic single row, two rows split the 20 keys evenly.
 */
class SpecialKeysBarLayoutTest {

    @Test
    fun missingPreferencesFallBackToOneRow() {
        assertEquals(1, specialKeysBarRows(null))
    }

    @Test
    fun prefKeyIsStable() {
        assertEquals("specialKeysBarRows", PREF_SPECIAL_KEYS_BAR_ROWS)
    }

    @Test
    fun twoRowsSplitTheKeysEvenlyWithoutLoss() {
        val one = specialKeyRows(1)
        val two = specialKeyRows(2)
        assertEquals(1, one.size)
        assertEquals(2, two.size)
        assertEquals(one.flatten().size, two.flatten().size)
        assertEquals(one.flatten(), two.flatten())
        assertTrue(two[0].size >= two[1].size)
        // Navigation + modifiers + Esc/Tab land on the first row.
        assertTrue(two[0].map { it.keyName }.containsAll(listOf("LEFT", "CTRL", "ALT", "SHIFT", "ESC", "TAB")))
    }

    @Test
    fun barHeightGrowsForTwoRows() {
        assertEquals(48.dp, specialKeysBarHeightDp(1))
        assertEquals(92.dp, specialKeysBarHeightDp(2))
    }
}
