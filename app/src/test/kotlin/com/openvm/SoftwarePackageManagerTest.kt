package com.openvm

import com.openvm.ui.components.SoftwareCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Catalog id → guest package-name mapping ([SoftwarePackageManager]):
 * per-pm quirks, unknown ids / pms → null, and catalog coverage policy.
 */
class SoftwarePackageManagerTest {

    private val binaryPms = listOf("apt", "dnf", "yum", "pacman", "apk", "zypper", "xbps")

    @Test
    fun chromiumResolvesOnEveryBinaryPm() {
        for (pmId in binaryPms) {
            assertEquals("chromium on $pmId", "chromium", SoftwarePackageManager.packageNameFor("chromium", pmId))
        }
    }

    @Test
    fun firefoxFollowsTheFirefoxPkgPattern() {
        assertEquals("firefox", SoftwarePackageManager.packageNameFor("firefox", "apt"))
        assertEquals("firefox", SoftwarePackageManager.packageNameFor("firefox", "pacman"))
        assertEquals("MozillaFirefox", SoftwarePackageManager.packageNameFor("firefox", "zypper")) // openSUSE
        assertEquals("firefox", SoftwarePackageManager.packageNameFor("firefox", "xbps"))
        assertEquals("firefox", SoftwarePackageManager.packageNameFor("firefox", "dnf"))
        assertEquals("firefox", SoftwarePackageManager.packageNameFor("firefox", "apk"))
    }

    @Test
    fun zypperFirefoxIsMozillaFirefox() {
        // openSUSE quirk — must match PackageManagerRegistry.firefoxPkg.
        assertEquals("MozillaFirefox", SoftwarePackageManager.packageNameFor("firefox", "zypper"))
    }

    @Test
    fun neovimResolvesOnEveryBinaryPm() {
        for (pmId in binaryPms) {
            assertEquals("neovim on $pmId", "neovim", SoftwarePackageManager.packageNameFor("neovim", pmId))
        }
    }

    @Test
    fun unknownCatalogIdReturnsNull() {
        assertNull(SoftwarePackageManager.packageNameFor("definitely-not-an-app", "apt"))
        assertNull(SoftwarePackageManager.packageNameFor("", "apt"))
    }

    @Test
    fun unknownPmIdReturnsNull() {
        assertNull(SoftwarePackageManager.packageNameFor("firefox", "unknown-pm"))
        assertNull(SoftwarePackageManager.packageNameFor("chromium", ""))
        assertNull(SoftwarePackageManager.packageNameFor("neovim", "apt-get-typo"))
    }

    @Test
    fun minimalAndSourceBasedPmsOfferNoCatalogApps() {
        // gentoo/nix/guix/openwrt/slackware: no safe one-shot batch mapping.
        for (pmId in listOf("emerge", "nix", "guix", "opkg", "none")) {
            for (choice in SoftwareCatalog.defaultCatalogue()) {
                assertNull(
                    "${choice.id} on $pmId",
                    SoftwarePackageManager.packageNameFor(choice.id, pmId)
                )
            }
        }
    }

    @Test
    fun knownPerDistroQuirks() {
        // code-oss: only distros that package the OSS build in a default repo.
        assertNull("code-oss is not in Debian/Ubuntu default repos", SoftwarePackageManager.packageNameFor("code-oss", "apt"))
        assertEquals("code", SoftwarePackageManager.packageNameFor("code-oss", "pacman"))
        assertEquals("code-oss", SoftwarePackageManager.packageNameFor("code-oss", "apk"))
        assertNull(SoftwarePackageManager.packageNameFor("code-oss", "dnf"))
        assertNull(SoftwarePackageManager.packageNameFor("code-oss", "zypper"))
        assertNull(SoftwarePackageManager.packageNameFor("code-oss", "xbps"))
        // dolphin on apt keeps the plain name.
        assertEquals("dolphin", SoftwarePackageManager.packageNameFor("dolphin", "apt"))
    }

    @Test
    fun everyCatalogIdMapsOnAptExceptCodeOss() {
        // Documents the "best-effort mapping" policy: everything common is
        // offered on apt; code-oss needs Microsoft's third-party repo.
        for (choice in SoftwareCatalog.defaultCatalogue()) {
            val pkg = SoftwarePackageManager.packageNameFor(choice.id, "apt")
            if (choice.id == "code-oss") {
                assertNull(pkg)
            } else {
                assertEquals("apt package for ${choice.id}", choice.id, pkg)
            }
        }
    }

    @Test
    fun resolveSoftwareIdPassesRawPackageNamesThrough() {
        // Free-text installs are stored verbatim in ContainerConfig.software —
        // they must round-trip even when they are not catalog ids.
        assertEquals("htop", SoftwarePackageManager.resolveSoftwareId("htop", "apt"))
        assertEquals("htop", SoftwarePackageManager.resolveSoftwareId("htop", "pacman"))
        // Catalog ids that are not offered stay null (skipped with a log line).
        assertNull(SoftwarePackageManager.resolveSoftwareId("code-oss", "apt"))
        // Offered catalog ids resolve to their real package names.
        assertEquals("firefox", SoftwarePackageManager.resolveSoftwareId("firefox", "apt"))
        assertEquals(
            "MozillaFirefox",
            SoftwarePackageManager.resolveSoftwareId("firefox", "zypper")
        )
    }

    @Test
    fun isPlausiblePackageNameRejectsSpacesAndBlanks() {
        assertTrue(SoftwarePackageManager.isPlausiblePackageName("htop"))
        assertTrue(SoftwarePackageManager.isPlausiblePackageName("  htop "))
        assertEquals(false, SoftwarePackageManager.isPlausiblePackageName(""))
        assertEquals(false, SoftwarePackageManager.isPlausiblePackageName("   "))
        assertEquals(false, SoftwarePackageManager.isPlausiblePackageName("two words"))
        assertEquals(false, SoftwarePackageManager.isPlausiblePackageName("line\nbreak"))
    }

    @Test
    fun guestEnvForcesNoninteractiveApt() {
        assertEquals(
            mapOf("DEBIAN_FRONTEND" to "noninteractive"),
            SoftwarePackageManager.guestEnvFor("apt")
        )
        assertTrue(SoftwarePackageManager.guestEnvFor("pacman").isEmpty())
        assertTrue(SoftwarePackageManager.guestEnvFor("zypper").isEmpty())
    }
}
