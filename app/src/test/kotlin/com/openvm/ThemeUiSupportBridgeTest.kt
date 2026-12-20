package com.openvm

import androidx.compose.ui.graphics.toArgb
import com.openvm.ui.screens.TerminalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Legacy-view theming bridge (ThemeUiSupport): Compose [TerminalTheme] colors
 * must survive the conversion to ARGB ints used by the status bar and the
 * legacy terminal TextViews, and the light-background detector must agree with
 * the terminal LIGHT theme.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ThemeUiSupportBridgeTest {

    @Test
    fun isColorLightDetectsLightAndDark() {
        assertTrue(ThemeUiSupport.isColorLight(android.graphics.Color.parseColor("#FFFFFF")))
        assertTrue(ThemeUiSupport.isColorLight(android.graphics.Color.parseColor("#F6F6F9")))
        assertFalse(ThemeUiSupport.isColorLight(android.graphics.Color.parseColor("#000000")))
        assertFalse(ThemeUiSupport.isColorLight(android.graphics.Color.parseColor("#0A0C0F")))
    }

    @Test
    fun terminalThemeResolvesKnownAndFallsBackToDefault() {
        assertEquals(TerminalTheme.DRACULA, ThemeUiSupport.terminalTheme("dracula"))
        assertEquals(TerminalTheme.DEFAULT, ThemeUiSupport.terminalTheme("does-not-exist"))
    }

    @Test
    fun argbHelpersMatchTheActiveTerminalTheme() {
        val theme = TerminalTheme.NORD
        assertEquals(theme.backgroundColor.toArgb(), ThemeUiSupport.terminalBackgroundArgb(theme.id))
        assertEquals(theme.textColor.toArgb(), ThemeUiSupport.terminalTextArgb(theme.id))
        assertEquals(theme.accentColor.toArgb(), ThemeUiSupport.terminalCursorArgb(theme.id))
        // Tab bar intentionally matches the canvas so the bar blends in.
        assertEquals(
            theme.backgroundColor.toArgb(),
            ThemeUiSupport.terminalTabBarArgb(theme.id)
        )
    }

    @Test
    fun lightTerminalThemeIsDetectedAsLightBackground() {
        // Status-bar icon contrast is driven by the terminal canvas color.
        val lightBg = ThemeUiSupport.terminalBackgroundArgb(TerminalTheme.LIGHT.id)
        assertTrue("LIGHT theme canvas must read as light", ThemeUiSupport.isColorLight(lightBg))
        val darkBg = ThemeUiSupport.terminalBackgroundArgb(TerminalTheme.DEFAULT.id)
        assertFalse("DEFAULT theme canvas must read as dark", ThemeUiSupport.isColorLight(darkBg))
    }
}
