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
    fun devToolsMapPerPackageManager() {
        // Node.js everywhere; npm bundled on pacman/xbps.
        for (pmId in binaryPms) {
            assertEquals("nodejs on $pmId", "nodejs", SoftwarePackageManager.packageNameFor("nodejs", pmId))
        }
        assertEquals("npm", SoftwarePackageManager.packageNameFor("npm", "apt"))
        assertEquals("npm", SoftwarePackageManager.packageNameFor("npm", "dnf"))
        assertEquals("npm", SoftwarePackageManager.packageNameFor("npm", "apk"))
        assertNull(SoftwarePackageManager.packageNameFor("npm", "pacman"))
        assertNull(SoftwarePackageManager.packageNameFor("npm", "xbps"))
        // Python: Arch calls it python; pip has per-pm names.
        assertEquals("python", SoftwarePackageManager.packageNameFor("python3", "pacman"))
        assertEquals("python3", SoftwarePackageManager.packageNameFor("python3", "apt"))
        assertEquals("python3-pip", SoftwarePackageManager.packageNameFor("pip", "apt"))
        assertEquals("python-pip", SoftwarePackageManager.packageNameFor("pip", "pacman"))
        assertEquals("py3-pip", SoftwarePackageManager.packageNameFor("pip", "apk"))
        // Build tools per family.
        assertEquals("build-essential", SoftwarePackageManager.packageNameFor("buildtools", "apt"))
        assertEquals("base-devel", SoftwarePackageManager.packageNameFor("buildtools", "pacman"))
        assertEquals("build-base", SoftwarePackageManager.packageNameFor("buildtools", "apk"))
        assertEquals("@development-tools", SoftwarePackageManager.packageNameFor("buildtools", "dnf"))
        // GitHub CLI naming.
        assertEquals("github-cli", SoftwarePackageManager.packageNameFor("gh", "pacman"))
        assertEquals("gh", SoftwarePackageManager.packageNameFor("gh", "dnf"))
        assertNull(SoftwarePackageManager.packageNameFor("gh", "apt"))
        // Universal small tools on every binary pm.
        for (pmId in binaryPms) {
            assertEquals("git on $pmId", "git", SoftwarePackageManager.packageNameFor("git", pmId))
            assertEquals("htop on $pmId", "htop", SoftwarePackageManager.packageNameFor("htop", pmId))
            assertEquals("tmux on $pmId", "tmux", SoftwarePackageManager.packageNameFor("tmux", pmId))
            assertEquals("curl on $pmId", "curl", SoftwarePackageManager.packageNameFor("curl", pmId))
        }
    }

    @Test
    fun opencodeIsNotAPackageManagerPackage() {
        // OpenCode CLI installs through npm inside SoftwareOps — it must NOT
        // resolve to a pm package name.
        assertNull(SoftwarePackageManager.packageNameFor("opencode", "apt"))
        assertNull(SoftwarePackageManager.packageNameFor("opencode", "pacman"))
        assertEquals("opencode-ai", SoftwarePackageManager.OPENCODE_NPM_PACKAGE)
        // But it is a catalog id, so resolveSoftwareId never passes it through
        // as a raw package name.
        assertNull(SoftwarePackageManager.resolveSoftwareId("opencode", "apt"))
    }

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
    fun everyCatalogIdMapsOnAptExceptTheThirdPartyOnes() {
        // Documents the "best-effort mapping" policy: everything common is
        // offered on apt; code-oss (Microsoft repo), gh (cli.github.com) and
        // opencode (npm-only) are not. pip and buildtools carry their
        // distro-specific Debian names.
        val aptNames = mapOf(
            "pip" to "python3-pip",
            "buildtools" to "build-essential",
            // Server split package on Debian (sshd setup handled by GuestServices).
            "sshd" to "openssh-server",
        )
        for (choice in SoftwareCatalog.defaultCatalogue()) {
            val pkg = SoftwarePackageManager.packageNameFor(choice.id, "apt")
            when (choice.id) {
                "code-oss", "gh", "opencode" -> assertNull(pkg)
                else -> assertEquals(
                    "apt package for ${choice.id}",
                    aptNames[choice.id] ?: choice.id,
                    pkg,
                )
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
