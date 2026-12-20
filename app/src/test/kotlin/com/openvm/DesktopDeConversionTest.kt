package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Debug-only DE conversion mapping (XFCE / MATE / LXQt) and the launch-script
 * detection that drives prep rewrites after a convert.
 */
class DesktopDeConversionTest {

    @Test
    fun normalizeDeCanonicalizesKnownIds() {
        assertEquals("xfce4", DesktopDeConversion.normalizeDe("xfce"))
        assertEquals("xfce4", DesktopDeConversion.normalizeDe("Xfce4"))
        assertEquals("xfce4", DesktopDeConversion.normalizeDe("xfce4 "))
        assertEquals("mate", DesktopDeConversion.normalizeDe("MATE"))
        assertEquals("lxqt", DesktopDeConversion.normalizeDe("LXQt"))
        assertEquals("hyprland", DesktopDeConversion.normalizeDe("Hyprland"))
    }

    @Test
    fun normalizeDePassesThroughUnknownAndBlank() {
        assertEquals("", DesktopDeConversion.normalizeDe(null))
        assertEquals("", DesktopDeConversion.normalizeDe("   "))
        assertEquals("kde", DesktopDeConversion.normalizeDe("kde"))
    }

    @Test
    fun supportedTargetsAreXfceMateLxqtOnly() {
        assertTrue(DesktopDeConversion.isSupportedTarget("xfce4"))
        assertTrue(DesktopDeConversion.isSupportedTarget("mate"))
        assertTrue(DesktopDeConversion.isSupportedTarget("lxqt"))
        // KDE exists as an install preset but is not a one-click convert target.
        assertFalse(DesktopDeConversion.isSupportedTarget("kde"))
        assertFalse(DesktopDeConversion.isSupportedTarget("hyprland"))
        assertFalse(DesktopDeConversion.isSupportedTarget(""))
    }

    @Test
    fun expectedStartCmdMapsEachDe() {
        assertEquals("startxfce4", DesktopDeConversion.expectedStartCmd("xfce4"))
        assertEquals("mate-session", DesktopDeConversion.expectedStartCmd("mate"))
        assertEquals("lxqt-session", DesktopDeConversion.expectedStartCmd("lxqt"))
        assertEquals("Hyprland", DesktopDeConversion.expectedStartCmd("hyprland"))
        // Unknown DE: identity (the converter refuses it earlier via isSupportedTarget).
        assertEquals("kde", DesktopDeConversion.expectedStartCmd("kde"))
    }

    @Test
    fun defaultWmPerDe() {
        assertEquals("marco", DesktopDeConversion.defaultWmForDe("mate"))
        assertEquals("openbox", DesktopDeConversion.defaultWmForDe("lxqt"))
        // XFCE bundles its own WM (xfwm4) — no extra WM needed.
        assertEquals("none", DesktopDeConversion.defaultWmForDe("xfce4"))
        assertEquals("none", DesktopDeConversion.defaultWmForDe("kde"))
    }

    @Test
    fun launchScriptMatchesDeForAllSupportedTargets() {
        val mateScript = "#!/bin/sh\necho \"Starting mate-session on \$DISPLAY…\"\nexec mate-session\n"
        assertTrue(DesktopDeConversion.launchScriptMatchesDe(mateScript, "mate"))
        assertFalse(DesktopDeConversion.launchScriptMatchesDe(mateScript, "lxqt"))
        assertFalse(DesktopDeConversion.launchScriptMatchesDe(mateScript, "xfce4"))

        val lxqtScript = "#!/bin/sh\necho \"Starting lxqt-session on \$DISPLAY…\"\n"
        assertTrue(DesktopDeConversion.launchScriptMatchesDe(lxqtScript, "lxqt"))
        // startlxqt is also a valid LXQt entry point.
        val startlxqtScript = "#!/bin/sh\necho \"Starting startlxqt on \$DISPLAY…\"\n"
        assertTrue(DesktopDeConversion.launchScriptMatchesDe(startlxqtScript, "lxqt"))

        val xfceScript = "#!/bin/sh\necho \"Starting startxfce4 on \$DISPLAY…\"\n"
        assertTrue(DesktopDeConversion.launchScriptMatchesDe(xfceScript, "xfce4"))
        val miniScript =
            "#!/bin/sh\necho \"Starting /usr/local/bin/openvm-xfce-session on \$DISPLAY…\"\n"
        assertTrue(DesktopDeConversion.launchScriptMatchesDe(miniScript, "xfce4"))
    }

    @Test
    fun launchScriptDoesNotMatchOnBareDeMentions() {
        // Case patterns mention other DEs; only the baked start command counts.
        val script = """
            #!/bin/sh
            # fallbacks: mate-session / lxqt-session / startxfce4
            echo "Starting mate-session on ${'$'}DISPLAY…"
        """.trimIndent()
        assertFalse(DesktopDeConversion.launchScriptMatchesDe(script, "xfce4"))
        assertFalse(DesktopDeConversion.launchScriptMatchesDe(script, "lxqt"))
    }

    @Test
    fun launchScriptMatchesDeRejectsBlankInputs() {
        assertFalse(DesktopDeConversion.launchScriptMatchesDe("", "xfce4"))
        assertFalse(DesktopDeConversion.launchScriptMatchesDe("anything", ""))
        assertFalse(DesktopDeConversion.launchScriptMatchesDe("anything", "  "))
    }

    @Test
    fun launchScriptMatchesDeAcceptsUnknownDe() {
        // Unknown DE (e.g. kde) — nothing to detect, treat as matching so prep
        // does not force a pointless rewrite.
        assertTrue(DesktopDeConversion.launchScriptMatchesDe("echo 'Starting startplasma-x11…'", "kde"))
    }

    @Test
    fun sameDeComparesNormalizedValues() {
        assertTrue(DesktopDeConversion.sameDe("xfce", "xfce4"))
        assertTrue(DesktopDeConversion.sameDe("XFCE4", "xfce"))
        assertFalse(DesktopDeConversion.sameDe("xfce4", "mate"))
        assertFalse(DesktopDeConversion.sameDe(null, "xfce4"))
        assertFalse(DesktopDeConversion.sameDe("xfce4", ""))
    }

    @Test
    fun suggestedNameReplacesAutoGeneratedNamesOnly() {
        val standard = "Debian / MATE"
        assertEquals(standard, DesktopDeConversion.suggestedName("debian", "mate", ""))
        assertEquals(standard, DesktopDeConversion.suggestedName("debian", "mate", "Debian / XFCE"))
        assertEquals(standard, DesktopDeConversion.suggestedName("debian", "mate", "debian"))
        assertEquals(standard, DesktopDeConversion.suggestedName("debian", "mate", "Debian + XFCE"))
        // A user's custom name survives the conversion.
        assertEquals("Work laptop", DesktopDeConversion.suggestedName("debian", "mate", "Work laptop"))
    }

    @Test
    fun guestStampPathsAreStable() {
        assertEquals("var/lib/openvm/desktop_de", DesktopDeConversion.GUEST_DESKTOP_DE_REL)
        assertEquals("var/lib/openvm/start_cmd", DesktopDeConversion.GUEST_START_CMD_REL)
    }
}
