package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Guest terminal appearance resolution: theme-source pref fallback, settings
 * file ordering (user rc → xfconf → system rc), skip of files without
 * appearance keys, and cursor property propagation.
 */
class GuestTerminalAppearancePrefsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun themeSource_unknownValueFallsBackToMatchGui() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putString(GuestTerminalAppearance.PREF_THEME_SOURCE, "bogus")
            .apply()
        assertEquals(GuestTerminalAppearance.SOURCE_MATCH_GUI, GuestTerminalAppearance.themeSource(prefs))
        assertTrue(GuestTerminalAppearance.isMatchGui(prefs))
    }

    @Test
    fun themeSource_explicitAppValueIsKept() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putString(GuestTerminalAppearance.PREF_THEME_SOURCE, GuestTerminalAppearance.SOURCE_APP)
            .apply()
        assertEquals(GuestTerminalAppearance.SOURCE_APP, GuestTerminalAppearance.themeSource(prefs))
    }

    @Test
    fun loadPrefs_skipsRcWithoutAppearanceKeysAndFallsToXfconf() {
        val rootfs = tmp.newFolder("rootfs")
        // terminalrc with only unrelated keys must be skipped, not treated as a match.
        val rc = File(rootfs, "home/u/.config/xfce4/terminal/terminalrc")
        rc.parentFile!!.mkdirs()
        rc.writeText("[Configuration]\nMiscBell=TRUE\nScrollingLines=100\n")
        val xml = File(rootfs, "home/u/.config/xfce4/xfconf/xfce-perchannel-xml/xfce4-terminal.xml")
        xml.parentFile!!.mkdirs()
        xml.writeText(
            """
            <channel name="xfce4-terminal" version="1.0">
              <property name="color-background" type="string" value="#282a36"/>
            </channel>
            """.trimIndent()
        )
        val loaded = GuestTerminalAppearance.loadGuestTerminalPrefs(rootfs, "u")
        assertNotNull(loaded)
        assertEquals(xml.absolutePath, loaded!!.sourcePath)
        assertEquals(TerminalColorMath.parseHexRgb("#282a36"), loaded.settings.colorBackground)
    }

    @Test
    fun loadPrefs_fallsBackToSystemTerminalrc() {
        val rootfs = tmp.newFolder("rootfs2")
        val sys = File(rootfs, "etc/xdg/xfce4/terminal/terminalrc")
        sys.parentFile!!.mkdirs()
        sys.writeText("[Configuration]\nColorBackground=#101010\n")
        val loaded = GuestTerminalAppearance.loadGuestTerminalPrefs(rootfs, "u")
        assertNotNull(loaded)
        assertEquals(sys.absolutePath, loaded!!.sourcePath)
        assertEquals(TerminalColorMath.parseHexRgb("#101010"), loaded.settings.colorBackground)
    }

    @Test
    fun loadPrefs_blankRcIsSkipped() {
        val rootfs = tmp.newFolder("rootfs3")
        val rc = File(rootfs, "home/u/.config/xfce4/terminal/terminalrc")
        rc.parentFile!!.mkdirs()
        rc.writeText("\n \n")
        assertNull(GuestTerminalAppearance.loadGuestTerminalPrefs(rootfs, "u"))
    }

    @Test
    fun loadPrefs_cursorShapeAndBlinkPropagate() {
        val rootfs = tmp.newFolder("rootfs4")
        val rc = File(rootfs, "home/u/.config/xfce4/terminal/terminalrc")
        rc.parentFile!!.mkdirs()
        rc.writeText(
            "[Configuration]\nColorForeground=#ffffff\n" +
                "MiscCursorBlinks=true\nMiscCursorShape=TERMINAL_CURSOR_SHAPE_UNDERLINE\n"
        )
        val loaded = GuestTerminalAppearance.loadGuestTerminalPrefs(rootfs, "u")
        assertNotNull(loaded)
        assertTrue(loaded!!.cursorBlinks)
        assertEquals(TerminalCursorShape.UNDERLINE, loaded.cursorShape)
    }

    @Test
    fun resolve_matchGuiUsesSystemRcWhenUserHasNone() {
        val rootfs = tmp.newFolder("rootfs5")
        File(rootfs, "bin").mkdirs()
        File(rootfs, "bin/bash").writeText("b")
        val sys = File(rootfs, "etc/xdg/xfce4/terminal/terminalrc")
        sys.parentFile!!.mkdirs()
        sys.writeText("[Configuration]\nColorBackground=#282a36\nColorForeground=#f8f8f2\n")

        val resolved = GuestTerminalAppearance.resolve(
            rootfs, "u", null, TerminalColorScheme.oneDark()
        )
        assertTrue(resolved.matchedGui)
        assertEquals(TerminalColorMath.parseHexRgb("#282a36"), resolved.scheme.defaultBg)
        assertEquals(TerminalColorMath.parseHexRgb("#f8f8f2"), resolved.scheme.defaultFg)
        assertEquals(GuestTerminalAppearance.Shell.BASH, resolved.shell)
    }

    @Test
    fun resolve_xfceFontHintFallsBackToMesloWhenNoGuestFontExists() {
        val rootfs = tmp.newFolder("rootfs6")
        File(rootfs, "bin").mkdirs()
        File(rootfs, "bin/bash").writeText("b")
        // Match GUI, no terminalrc anywhere, no fonts installed.
        val resolved = GuestTerminalAppearance.resolve(
            rootfs, "u", null, TerminalColorScheme.oneDark()
        )
        assertFalse(resolved.matchedGui)

        assertNull(resolved.fontFile)
        // Default nerd-font hint so the terminal still gets icon glyphs.
        assertEquals("MesloLGS NF", resolved.fontFamilyHint)
    }
}
