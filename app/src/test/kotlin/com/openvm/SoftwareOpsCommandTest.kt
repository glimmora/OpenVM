package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Batch install / remove command construction ([SoftwarePackageManager]):
 * pm templates, safe quoting, and the null contracts (no cmd / empty batch).
 */
class SoftwareOpsCommandTest {

    @Test
    fun aptInstallCommandQuotesEveryPackage() {
        assertEquals(
            "apt install -y 'vlc' 'mpv'",
            SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.APT, listOf("vlc", "mpv"))
        )
    }

    @Test
    fun pacmanInstallAndRemoveUseTheirTemplates() {
        assertEquals(
            "pacman -S --needed --noconfirm 'firefox' 'chromium'",
            SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.PACMAN, listOf("firefox", "chromium"))
        )
        assertEquals(
            "pacman -Rns --noconfirm 'firefox'",
            SoftwarePackageManager.buildRemoveCommand(PackageManagerRegistry.PACMAN, listOf("firefox"))
        )
    }

    @Test
    fun zypperRemoveCommandQuotesTheMozillaFirefoxName() {
        assertEquals(
            "zypper --non-interactive remove 'MozillaFirefox'",
            SoftwarePackageManager.buildRemoveCommand(PackageManagerRegistry.ZYPPER, listOf("MozillaFirefox"))
        )
    }

    @Test
    fun xbpsInstallCommandFollowsTheTemplate() {
        assertEquals(
            "xbps-install -y 'neovim'",
            SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.XBPS, listOf("neovim"))
        )
    }

    @Test
    fun minimalPmWithNullCmdsBuildsNothing() {
        // slackware (NONE) has no package manager at all.
        assertNull(SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.NONE, listOf("vlc")))
        assertNull(SoftwarePackageManager.buildRemoveCommand(PackageManagerRegistry.NONE, listOf("vlc")))
    }

    @Test
    fun emptyOrBlankBatchReturnsNull() {
        assertNull(SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.APT, emptyList()))
        assertNull(SoftwarePackageManager.buildRemoveCommand(PackageManagerRegistry.APT, emptyList()))
        assertNull(SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.APT, listOf("  ", "")))
    }

    @Test
    fun namesWithWhitespaceAreDroppedNotQuoted() {
        // A "package name" containing spaces is not a package name — dropping
        // it (→ null when nothing remains) keeps the command well-formed.
        assertNull(SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.APT, listOf("a b")))
        assertEquals(
            "apt install -y 'vlc'",
            SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.APT, listOf("a b", "vlc"))
        )
    }

    @Test
    fun hostilePackageNamesStaySingleQuoted() {
        // Injection attempts must land inside single quotes, never break out.
        assertEquals(
            "apt install -y 'a'\\''b'",
            SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.APT, listOf("a'b"))
        )
        assertEquals(
            "apt install -y '\$(whoami)'",
            SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.APT, listOf("\$(whoami)"))
        )
        assertEquals(
            "apt install -y 'pkg;rm'",
            SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.APT, listOf("pkg;rm"))
        )
    }

    @Test
    fun shellQuoteEscapesSingleQuotesOnly() {
        assertEquals("'vlc'", SoftwarePackageManager.shellQuote("vlc"))
        assertEquals("'a'\\''b'", SoftwarePackageManager.shellQuote("a'b"))
        assertEquals("''", SoftwarePackageManager.shellQuote(""))
    }

    @Test
    fun minimalOpkgStillBuildsItsCommands() {
        assertEquals(
            "opkg install 'htop'",
            SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.OPKG, listOf("htop"))
        )
        assertEquals(
            "opkg remove 'htop'",
            SoftwarePackageManager.buildRemoveCommand(PackageManagerRegistry.OPKG, listOf("htop"))
        )
    }

    @Test
    fun apkCommandsUseAddAndDel() {
        assertEquals(
            "apk add 'firefox'",
            SoftwarePackageManager.buildInstallCommand(PackageManagerRegistry.APK, listOf("firefox"))
        )
        assertEquals(
            "apk del 'firefox'",
            SoftwarePackageManager.buildRemoveCommand(PackageManagerRegistry.APK, listOf("firefox"))
        )
    }
}
