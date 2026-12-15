package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnippetStoreTest {

    @Test
    fun defaultSnippetsAreNonEmptyWithStableIds() {
        val defaults = SnippetStore.defaultSnippets()
        assertTrue(defaults.size >= 5)
        assertTrue(defaults.all { it.id.startsWith("snip_") })
        assertTrue(defaults.any { it.variablesString == "port" })
        // unique ids
        assertEquals(defaults.size, defaults.map { it.id }.toSet().size)
    }

    @Test
    fun defaultSnippetsUseRealPackageManagerPerDistro() {
        // Arch → pacman (full -Syu flow, never a Debian apt fallback)
        val arch = SnippetStore.defaultSnippets("archlinux")
        assertTrue(arch.any { it.command.contains("pacman -Syu") })
        assertFalse(arch.any { it.command.contains("apt") })

        // Void → xbps, not Debian
        val voidLinux = SnippetStore.defaultSnippets("void")
        assertTrue(voidLinux.any { it.command.contains("xbps-install") })
        assertFalse(voidLinux.any { it.command.contains("apt") })

        // Fedora → dnf; Alpine → apk; Debian family stays apt
        assertTrue(SnippetStore.defaultSnippets("fedora").any { it.command.contains("dnf") })
        assertTrue(SnippetStore.defaultSnippets("alpine").any { it.command.contains("apk") })
        assertTrue(SnippetStore.defaultSnippets("debian").any { it.command.contains("apt") })

        // Unknown distro → NO package-manager commands (no Debian hardcode)
        assertFalse(SnippetStore.defaultSnippets("notadistro").any { it.command.contains("apt") })
    }

    @Test
    fun defaultSnippetsFirefoxPerPackageManager() {
        // openSUSE names the package MozillaFirefox; Arch keeps `firefox`.
        assertTrue(
            SnippetStore.defaultSnippets("opensuse").any { it.command.contains("MozillaFirefox") }
        )
        assertTrue(
            SnippetStore.defaultSnippets("archlinux").any { it.command.endsWith(" firefox") }
        )
    }
}
