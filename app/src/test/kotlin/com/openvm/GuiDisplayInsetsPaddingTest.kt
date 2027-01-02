package com.openvm

import androidx.compose.ui.unit.dp
import com.openvm.ui.screens.GUI_KEY_BAR_HEIGHT_DP
import com.openvm.ui.screens.guiDisplayExtraBottomPadding
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Display-view bottom clearance composition. The status/nav-bar part is applied
 * by windowInsetsPadding in GuiScreen; these tests pin the fixed SpecialKeysBar
 * part so the display clears the key bar stack exactly (no drift, no overlap).
 */
class GuiDisplayInsetsPaddingTest {

    @Test
    fun clearsKeyBarOnlyInReseedMode() {
        // Reseed (resize) mode: display clears the key bar on top of the nav inset.
        assertEquals(
            GUI_KEY_BAR_HEIGHT_DP.dp,
            guiDisplayExtraBottomPadding(showKeyBar = true, reseed = true)
        )
        // Pan mode: display stays full-height by design; the key bar overlays it.
        assertEquals(0.dp, guiDisplayExtraBottomPadding(showKeyBar = true, reseed = false))
        // Without the key bar only the nav-bar inset (windowInsetsPadding) applies.
        assertEquals(0.dp, guiDisplayExtraBottomPadding(showKeyBar = false, reseed = true))
        assertEquals(0.dp, guiDisplayExtraBottomPadding(showKeyBar = false, reseed = false))
    }

    @Test
    fun keyBarHeightStaysAt48Dp() {
        // The SpecialKeysBar Box in GuiScreen and the display bottom padding share
        // this constant, so the two can never drift apart.
        assertEquals(48, GUI_KEY_BAR_HEIGHT_DP)
    }
}
