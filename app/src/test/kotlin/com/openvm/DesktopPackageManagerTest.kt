package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Desktop package table ([DesktopPackageManager]) and bookkeeping helpers
 * ([DesktopOps] companion): the lists must mirror the golden-image build
 * pipeline (build-images.yml install_desktop) so a runtime install matches
 * the prebuilt desktop variants.
 */
class DesktopPackageManagerTest {

    private val binaryPms = listOf("apt", "dnf", "yum", "pacman", "apk", "zypper", "xbps")

    @Test
    fun everyBinaryPmCoversTheCoreDesktops() {
        for (pmId in binaryPms) {
            for (desktopId in listOf("xfce4", "mate", "lxqt", "kde", "icewm", "i3", "openbox")) {
                val pkgs = DesktopPackageManager.packagesFor(desktopId, pmId)
                assertNotNull("$desktopId must be packaged on $pmId", pkgs)
                assertTrue(pkgs!!.isNotEmpty())
                assertTrue(
                    "$desktopId package names must have no spaces on $pmId",
                    pkgs.all { !it.contains(' ') }
                )
            }
        }
    }

    @Test
    fun knownNotPackagedCombosHideTheirTile() {
        // Alpine does not package cinnamon-session (same skip as the image CI);
        // the Wayland Hyprland stack only exists on Arch.
        assertNull(DesktopPackageManager.packagesFor("cinnamon", "apk"))
        assertNull(DesktopPackageManager.packagesFor("hyprland", "apt"))
        assertNull(DesktopPackageManager.packagesFor("hyprland", "dnf"))
        assertNotNull(DesktopPackageManager.packagesFor("hyprland", "pacman"))
        // Source-based / minimal distros are never offered.
        for (pmId in listOf("nix", "guix", "emerge", "opkg", "none")) {
            assertNull(DesktopPackageManager.packagesFor("xfce4", pmId))
            assertNull(DesktopPackageManager.basePackagesFor(pmId))
        }
    }

    @Test
    fun packageListsMirrorTheImageBuildPipeline() {
        // Spot checks straight from build-images.yml install_desktop.
        assertEquals(listOf("xfce4", "xfce4-terminal"), DesktopPackageManager.packagesFor("xfce4", "apt"))
        assertEquals(
            listOf("mate-session-manager", "mate-panel", "marco", "mate-terminal"),
            DesktopPackageManager.packagesFor("mate", "apk")
        )
        assertEquals(listOf("@lxqt-desktop"), DesktopPackageManager.packagesFor("lxqt", "dnf"))
        assertEquals(
            listOf("plasma-desktop", "plasma-workspace", "konsole"),
            DesktopPackageManager.packagesFor("kde", "apk")
        )
        assertEquals(
            listOf("cinnamon", "cinnamon-session", "gnome-terminal"),
            DesktopPackageManager.packagesFor("cinnamon", "dnf")
        )
        assertEquals(listOf("patterns-openSUSE-lxde"), DesktopPackageManager.packagesFor("lxde", "zypper"))
        assertEquals(
            listOf("i3-wm", "i3status", "i3lock", "rxvt-unicode"),
            DesktopPackageManager.packagesFor("i3", "apt")
        )
        assertEquals(listOf("i3", "i3status", "i3lock"), DesktopPackageManager.packagesFor("i3", "pacman"))
        assertEquals(listOf("openbox", "obconf", "lxpanel"), DesktopPackageManager.packagesFor("openbox", "apt"))
        assertEquals(
            listOf("hyprland", "waybar", "foot", "wofi", "xorg-xwayland", "polkit"),
            DesktopPackageManager.packagesFor("hyprland", "pacman")
        )
    }

    @Test
    fun baseSessionDepsExistForEveryBinaryPm() {
        for (pmId in binaryPms) {
            val base = DesktopPackageManager.basePackagesFor(pmId)
            assertNotNull("base deps must exist on $pmId", base)
            assertTrue(base!!.contains("dbus") || base.any { it.startsWith("dbus") })
            assertTrue(base.any { it.contains("xterm") || it.contains("fonts") })
        }
    }

    @Test
    fun managedDesktopsMatchTheLauncherSupport() {
        // Every managed id resolves a start command in resolveStartCmd.
        val launchable = setOf("xfce4", "mate", "lxqt", "kde", "cinnamon", "lxde", "icewm", "i3", "openbox", "hyprland")
        assertEquals(launchable, DesktopPackageManager.MANAGED_DESKTOPS.toSet())
        for (id in DesktopPackageManager.MANAGED_DESKTOPS) {
            assertTrue(
                "$id must have a deLabel for the sheet",
                ContainerConfig.deLabel(id).isNotBlank()
            )
        }
    }

    @Test
    fun desktopRecordsRoundTripThroughContainerSoftware() {
        val software = listOf("sshd", "desktop-xfce4", "desktop-kde", "htop")
        assertEquals(setOf("xfce4", "kde"), DesktopOps.recordedDesktops(software))
        assertEquals("desktop-mate", DesktopOps.recordIdFor("mate"))
        assertTrue(DesktopOps.recordedDesktops(listOf("sshd")).isEmpty())
    }

    @Test
    fun isCurrentNormalizesTheConfiguredDe() {
        val container = ContainerConfig(
            id = "c1", distro = "debian", de = "xfce4", wm = "none",
            name = "Test", username = "u", software = emptyList(),
            createdAt = 0L, isInstalled = true
        )
        assertTrue(DesktopOps.isCurrent(container, "xfce4"))
        assertTrue(DesktopOps.isCurrent(container, "xfce")) // normalizeDe folds the alias
        assertFalse(DesktopOps.isCurrent(container, "mate"))
    }
}
