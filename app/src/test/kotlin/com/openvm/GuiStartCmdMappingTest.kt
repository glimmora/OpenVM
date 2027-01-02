package com.openvm

import com.openvm.bootstrap.resolveStartCmd
import com.openvm.bootstrap.resolveStartCmdFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Distro → DE session command mapping used to bake openvm-launch
 * (XFCE / KDE / MATE / LXQt + WM-only and missing-DE fallbacks), kept in sync
 * with [DesktopDeConversion.expectedStartCmd] for the one-click converter.
 */
class GuiStartCmdMappingTest {

    @Test
    fun xfceX11UsesPlainStartCmdExceptArchMiniSession() {
        assertEquals("startxfce4", resolveStartCmd(false, "x11", "xfce4", "none"))
        assertEquals("startxfce4", resolveStartCmd(false, "x11", "xfce", "none"))
        // Arch + X11 + XFCE: mini session avoids Firefox session-restore OOM.
        assertEquals(
            "/usr/local/bin/openvm-xfce-session",
            resolveStartCmd(true, "x11", "xfce4", "none")
        )
    }

    @Test
    fun xfceWaylandNeverUsesTheMiniSession() {
        assertEquals(
            "startxfce4 --wayland",
            resolveStartCmd(true, "wayland", "xfce4", "none")
        )
        assertEquals(
            "startxfce4 --wayland",
            resolveStartCmd(false, "wayland", "xfce4", "none")
        )
    }

    @Test
    fun kdeMapsToPlasmaSessionPerMode() {
        assertEquals("startplasma-x11", resolveStartCmd(false, "x11", "kde", "none"))
        assertEquals("startplasma-wayland", resolveStartCmd(false, "wayland", "kde", "none"))
        // Arch never gets the mini session when KDE was selected.
        assertEquals("startplasma-x11", resolveStartCmd(true, "x11", "kde", "none"))
    }

    @Test
    fun mateAndLxqtMapToTheirSessions() {
        assertEquals("mate-session", resolveStartCmd(false, "x11", "mate", "none"))
        assertEquals("mate-session", resolveStartCmd(true, "x11", "mate", "none"))
        assertEquals("lxqt-session", resolveStartCmd(false, "x11", "lxqt", "none"))
        assertEquals("lxqt-session", resolveStartCmd(true, "x11", "lxqt", "none"))
    }

    @Test
    fun cinnamonLxdeAndIcewmMapToTheirSessions() {
        // Desktop variants published by build-desktop-variants.yml.
        assertEquals("cinnamon-session-cinnamon", resolveStartCmd(false, "x11", "cinnamon", "none"))
        assertEquals("startlxde", resolveStartCmd(false, "x11", "lxde", "none"))
        assertEquals("icewm-session", resolveStartCmd(false, "x11", "icewm", "none"))
        assertEquals("i3", resolveStartCmd(false, "x11", "i3", "none"))
        assertEquals("openbox-session", resolveStartCmd(false, "x11", "openbox", "none"))
        // Arch rootfs never gets the XFCE mini session for these.
        assertEquals("cinnamon-session-cinnamon", resolveStartCmd(true, "x11", "cinnamon", "none"))
        // Fallback resolver agrees.
        assertEquals("cinnamon-session-cinnamon", resolveStartCmdFallback(false, "x11", "cinnamon", "none"))
        assertEquals("startlxde", resolveStartCmdFallback(false, "x11", "lxde", "none"))
        assertEquals("icewm-session", resolveStartCmdFallback(false, "x11", "icewm", "none"))
    }

    @Test
    fun ubuntuDesktopMapsToGnomeSession() {
        assertEquals(
            "gnome-session --disable-acceleration-check",
            resolveStartCmd(false, "x11", "ubuntu-de", "none")
        )
    }

    @Test
    fun wmOnlyMappingWhenNoDeSelected() {
        assertEquals("openbox-session", resolveStartCmd(false, "x11", "none", "openbox"))
        assertEquals("awesome", resolveStartCmd(false, "x11", "none", "awesome"))
        assertEquals("i3", resolveStartCmd(false, "x11", "none", "i3"))
        assertEquals("mutter", resolveStartCmd(false, "x11", "none", "ubuntu-wm"))
    }

    @Test
    fun missingDeAndWmFallsBackToXfce() {
        assertEquals("startxfce4", resolveStartCmd(false, "x11", "none", "none"))
        assertEquals("startxfce4", resolveStartCmd(false, "x11", "", "none"))
        // Arch + X11 with nothing selected still gets the mini session.
        assertEquals(
            "/usr/local/bin/openvm-xfce-session",
            resolveStartCmd(true, "x11", "none", "none")
        )
        assertEquals(
            "/usr/local/bin/openvm-xfce-session",
            resolveStartCmd(true, "x11", "", "")
        )
    }

    @Test
    fun hyprlandWinsOverEverything() {
        assertEquals("Hyprland", resolveStartCmd(true, "x11", "hyprland", "openbox"))
        assertEquals("Hyprland", resolveStartCmd(false, "wayland", "hyprland", "none"))
    }

    @Test
    fun fallbackNeverUsesWaylandStartCmds() {
        // Arch + X11: fallback stays on the mini session.
        assertEquals(
            "/usr/local/bin/openvm-xfce-session",
            resolveStartCmdFallback(true, "x11", "xfce4", "none")
        )
        assertEquals(
            "/usr/local/bin/openvm-xfce-session",
            resolveStartCmdFallback(true, "x11", "kde", "none")
        )
        // Debian KDE fallback is the X11 session even in wayland mode.
        assertEquals("startplasma-x11", resolveStartCmdFallback(false, "wayland", "kde", "none"))
        assertEquals("mate-session", resolveStartCmdFallback(false, "wayland", "mate", "none"))
        assertEquals("lxqt-session", resolveStartCmdFallback(false, "wayland", "lxqt", "none"))
        assertEquals("startxfce4", resolveStartCmdFallback(false, "wayland", "xfce4", "none"))
        assertEquals("startxfce4", resolveStartCmdFallback(false, "x11", "none", "none"))
    }

    @Test
    fun expectedStartCmdStaysInSyncWithLauncherBake() {
        // The DE-conversion UI stamps expect these exact commands for non-Arch X11.
        assertEquals(
            DesktopDeConversion.expectedStartCmd("xfce4"),
            resolveStartCmd(false, "x11", "xfce4", "none")
        )
        assertEquals(
            DesktopDeConversion.expectedStartCmd("mate"),
            resolveStartCmd(false, "x11", "mate", "none")
        )
        assertEquals(
            DesktopDeConversion.expectedStartCmd("lxqt"),
            resolveStartCmd(false, "x11", "lxqt", "none")
        )
    }

    @Test
    fun miniSessionNeverSelectedForMateOrLxqtEvenOnArch() {
        assertTrue(
            resolveStartCmd(true, "x11", "mate", "none").endsWith("mate-session")
        )
        assertFalse(
            resolveStartCmd(true, "x11", "lxqt", "none")
                .contains("openvm-xfce-session")
        )
    }
}
