package com.openvm

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContainerConfigTest {

    @Test
    fun jsonRoundTripPreservesFields() {
        val original = ContainerConfig(
            id = "c1",
            distro = "debian",
            de = "xfce4",
            wm = "none",
            name = "My Debian",
            username = "user",
            software = listOf("firefox", "code"),
            createdAt = 1_700_000_000_000L,
            isInstalled = true,
            installRecommends = true,
            guiMode = "wayland"
        )
        val restored = ContainerConfig.fromJson(original.toJson())
        assertEquals(original, restored)
    }

    @Test
    fun fromJsonAppliesDefaultsForMissingKeys() {
        val json = JSONObject()
            .put("id", "legacy")
            .put("name", "Old")
        val cfg = ContainerConfig.fromJson(json)
        assertEquals("legacy", cfg.id)
        assertEquals("alpine", cfg.distro)
        assertEquals("xfce4", cfg.de)
        assertEquals("none", cfg.wm)
        assertEquals("OpenVM", cfg.username)
        assertTrue(cfg.software.isEmpty())
        assertFalse(cfg.isInstalled)
        assertFalse(cfg.installRecommends)
        assertEquals("x11", cfg.guiMode)
    }

    @Test
    fun deLabelKnownIds() {
        assertEquals("XFCE", ContainerConfig.deLabel("xfce4"))
        assertEquals("XFCE", ContainerConfig.deLabel("xfce"))
        assertEquals("MATE", ContainerConfig.deLabel("mate"))
        assertEquals("LXQt", ContainerConfig.deLabel("lxqt"))
        assertEquals("No Desktop", ContainerConfig.deLabel("none"))
        assertEquals("KDE", ContainerConfig.deLabel("kde"))
        assertEquals("Hyprland", ContainerConfig.deLabel("hyprland"))
    }

    @Test
    fun distroLabelAndColorKnownIds() {
        assertEquals("Debian", ContainerConfig.distroLabel("debian"))
        assertEquals("Arch Linux", ContainerConfig.distroLabel("archlinux"))
        assertEquals("Alpine", ContainerConfig.distroLabel("alpine"))
        assertEquals("Ubuntu", ContainerConfig.distroLabel("ubuntu"))
        assertEquals("Kali Linux", ContainerConfig.distroLabel("kali"))
        assertEquals("Fedora", ContainerConfig.distroLabel("fedora"))
        assertEquals("Void Linux", ContainerConfig.distroLabel("void"))
        assertEquals("openSUSE Leap", ContainerConfig.distroLabel("opensuse"))
        assertEquals("openSUSE Tumbleweed", ContainerConfig.distroLabel("opensuse-tumbleweed"))
        assertEquals("Artix", ContainerConfig.distroLabel("artix"))
        // v2 catalog expansion (2026-12)
        assertEquals("Manjaro", ContainerConfig.distroLabel("manjaro"))
        assertEquals("Rocky Linux", ContainerConfig.distroLabel("rocky"))
        assertEquals("AlmaLinux", ContainerConfig.distroLabel("alma"))
        assertEquals("Parrot Security", ContainerConfig.distroLabel("parrot"))
        assertEquals("Gentoo", ContainerConfig.distroLabel("gentoo"))
        assertEquals(0xFFD63384.toInt(), ContainerConfig.distroColor("debian"))
        assertEquals(0xFF1793D1.toInt(), ContainerConfig.distroColor("archlinux"))
        assertEquals(0xFF2777FF.toInt(), ContainerConfig.distroColor("kali"))
        assertEquals(0xFF3C6EB4.toInt(), ContainerConfig.distroColor("fedora"))
        assertEquals(0xFF478061.toInt(), ContainerConfig.distroColor("void"))
        assertEquals(0xFF73BA25.toInt(), ContainerConfig.distroColor("opensuse"))
        assertEquals(0xFF10A0CC.toInt(), ContainerConfig.distroColor("artix"))
        assertEquals(0xFF00E5FF.toInt(), ContainerConfig.distroColor("unknown"))
        // v2 accents
        assertEquals(0xFF35BF5C.toInt(), ContainerConfig.distroColor("manjaro"))
        assertEquals(0xFF10B981.toInt(), ContainerConfig.distroColor("rocky"))
        assertEquals(0xFF0B5394.toInt(), ContainerConfig.distroColor("alma"))
        assertEquals(0xFF0FB7DB.toInt(), ContainerConfig.distroColor("parrot"))
        assertEquals(0xFF54487A.toInt(), ContainerConfig.distroColor("gentoo"))
    }
}
