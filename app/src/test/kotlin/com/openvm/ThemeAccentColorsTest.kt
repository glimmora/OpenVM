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
            // android.graphics.Color is Kotlin-ified in SDK 37: parseColor now
            // lives on Color$Companion, and that field access crashes Robolectric's
            // API-28 sandbox (no Companion) with NoSuchFieldError. Parse by hand —
            // #RRGGBB is opaque ARGB, exactly like Color.parseColor.
            assertTrue("accent hex must be #RRGGBB", hex.length == 7 && hex.startsWith("#"))
            val color = java.lang.Long.decode(hex).toInt() or 0xFF000000.toInt()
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
