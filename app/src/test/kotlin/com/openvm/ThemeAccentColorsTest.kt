package com.openvm

import com.openvm.ui.screens.THEME_ACCENT_COLORS
import com.openvm.ui.theme.DEFAULT_ACCENT_HEX
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Accent picker contract (ThemeAppearanceSection):
 * - every swatch hex must parse (a typo here would render a grey circle);
 * - the first swatch is the brand default and matches the app-wide
 *   "openvm_accent" fallback used by SettingsScreen / GlobalSettingsSheet /
 *   MainScreen / BigScreenSettingsScreen and DEFAULT_ACCENT_HEX.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ThemeAccentColorsTest {

    @Test
    fun everyAccentHexParses() {
        assertTrue("accent palette must not be empty", THEME_ACCENT_COLORS.isNotEmpty())
        THEME_ACCENT_COLORS.forEach { hex ->
            val color = android.graphics.Color.parseColor(hex)
            assertTrue("accent $hex should have alpha", (color ushr 24) == 0xFF)
        }
    }

    @Test
    fun accentsAreUnique() {
        assertEquals(
            "duplicate swatches would waste picker space",
            THEME_ACCENT_COLORS.size,
            THEME_ACCENT_COLORS.distinct().size
        )
    }

    @Test
    fun firstSwatchIsBrandDefaultAndMatchesAppWideFallback() {
        assertEquals("#7C6CFF", THEME_ACCENT_COLORS.first())
        // All "openvm_accent" fallbacks across the app must agree so a fresh
        // install shows one accent before the user ever picks one.
        assertEquals("#7C6CFF", DEFAULT_ACCENT_HEX)
    }
}
