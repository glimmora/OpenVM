package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Distro → package-manager registry: canonical ids, alias normalization,
 * rootfs detection (os-release ID / ID_LIKE / name heuristics / debian_version),
 * the dnf→yum fallback, and per-PM metadata invariants.
 */
class PackageManagerRegistryTest {

    private fun rootfsWith(osRelease: String?, name: String = "osr"): File {
        val root = createTempDirectory("pm-$name").toFile()
        if (osRelease != null) {
            File(root, "etc").mkdirs()
            File(root, "etc/os-release").writeText(osRelease)
        }
        return root
    }

    @Test
    fun everyCanonicalDistroIdResolvesToItsPackageManager() {
        val expected = mapOf(
            // apt family
            "debian" to "apt", "ubuntu" to "apt", "kali" to "apt", "parrot" to "apt",
            "devuan" to "apt", "trisquel" to "apt", "deepin" to "apt", "pardus" to "apt",
            "openkylin" to "apt", "aosc" to "apt",
            // dnf family
            "fedora" to "dnf", "rocky" to "dnf", "alma" to "dnf", "centos" to "dnf",
            "oracle" to "dnf", "ubi" to "dnf", "amazonlinux" to "dnf", "openeuler" to "dnf",
            "photon" to "dnf", "anolis" to "dnf", "tencentos" to "dnf", "azurelinux" to "dnf",
            "mageia" to "dnf", "alt" to "dnf",
            // pacman family
            "archlinux" to "pacman", "manjaro" to "pacman", "artix" to "pacman",
            // apk family
            "alpine" to "apk", "wolfi" to "apk", "chimera" to "apk", "adelie" to "apk",
            // zypper family
            "opensuse" to "zypper", "opensuse-tumbleweed" to "zypper",
            // xbps
            "void" to "xbps",
            // nix / guix
            "nixos" to "nix", "nixos-full" to "nix", "guix" to "guix",
            // source-based / minimal
            "gentoo" to "emerge", "slackware" to "none", "openwrt" to "opkg"
        )
        for ((distro, pmId) in expected) {
            val pm = PackageManagerRegistry.forDistro(distro)
            assertNotNull("no pm for canonical distro $distro", pm)
            assertEquals("pm family for $distro", pmId, pm!!.id)
        }
        assertEquals(40, expected.size)
    }

    @Test
    fun aliasVariantsResolveToCanonicalDistros() {
        val aliasExpectations = mapOf(
            "arch" to "pacman", "archarm" to "pacman", "archarm64" to "pacman",
            "arch-linux" to "pacman", "archlinuxarm" to "pacman", "manjaro-arm" to "pacman",
            "raspbian" to "apt", "linuxmint" to "apt", "mint" to "apt",
            "almalinux" to "dnf", "centos-stream" to "dnf", "centoslinux" to "dnf",
            "oraclelinux" to "dnf", "amzn" to "dnf", "amazon" to "dnf",
            "mariner" to "dnf", "cbl-mariner" to "dnf", "altlinux" to "dnf",
            "opensuse-leap" to "zypper", "opensuse-microos" to "zypper",
            "suse" to "zypper",
            "void-linux" to "xbps", "guix-system" to "guix",
            "chimeralinux" to "apk", "postmarketos" to "apk"
        )
        for ((alias, pmId) in aliasExpectations) {
            assertEquals("alias $alias", pmId, PackageManagerRegistry.forDistro(alias)!!.id)
        }
    }

    @Test
    fun canonicalDistroIdNormalizesCaseAndUnderscores() {
        assertEquals("archlinux", PackageManagerRegistry.canonicalDistroId("ArchLinux"))
        assertEquals("opensuse-tumbleweed", PackageManagerRegistry.canonicalDistroId("openSUSE_Tumbleweed"))
        assertEquals("ubuntu", PackageManagerRegistry.canonicalDistroId("  Ubuntu  "))
        assertNull(PackageManagerRegistry.canonicalDistroId(null))
        assertNull(PackageManagerRegistry.canonicalDistroId(""))
        assertNull(PackageManagerRegistry.canonicalDistroId("   "))
        assertNull(PackageManagerRegistry.canonicalDistroId("unknown-distro"))
    }

    @Test
    fun forRootfsUsesOsReleaseIdFirst() {
        assertEquals("apk", PackageManagerRegistry.forRootfs(rootfsWith("ID=alpine\nNAME=\"Alpine Linux\"\n"))!!.id)
        assertEquals("dnf", PackageManagerRegistry.forRootfs(rootfsWith("ID=fedora\n"))!!.id)
        assertEquals(
            "pacman",
            PackageManagerRegistry.forRootfs(rootfsWith("ID=\"arch\"\n"))!!.id
        )
    }

    @Test
    fun forRootfsFallsBackToIdLike() {
        val root = rootfsWith("ID=myspin\nID_LIKE=\"debian rhel fedora\"\n", "idlike")
        assertEquals("apt", PackageManagerRegistry.forRootfs(root)!!.id)
        val root2 = rootfsWith("ID=myspin\nID_LIKE=suse\n", "idlike2")
        assertEquals("zypper", PackageManagerRegistry.forRootfs(root2)!!.id)
    }

    @Test
    fun forRootfsUsesNameHeuristicsWithoutUsableId() {
        assertEquals(
            "zypper",
            PackageManagerRegistry.forRootfs(rootfsWith("PRETTY_NAME=\"openSUSE Leap\"\n", "suse-name"))!!.id
        )
        assertEquals(
            "pacman",
            PackageManagerRegistry.forRootfs(rootfsWith("NAME=\"Arch Linux ARM\"\n", "arch-name"))!!.id
        )
        // The tumbleweed needle resolves through the suse family either way.
        assertEquals(
            "zypper",
            PackageManagerRegistry.forRootfs(rootfsWith("PRETTY_NAME=\"openSUSE Tumbleweed\"\n", "tw"))!!.id
        )
    }

    @Test
    fun forRootfsNeverFabricatesAPackageManager() {
        assertNull(PackageManagerRegistry.forRootfs(rootfsWith("ID=plan9\nNAME=\"Plan 9\"\n", "unknown")))
        assertNull(PackageManagerRegistry.forRootfs(rootfsWith(null, "empty")))
    }

    @Test
    fun forRootsHonorsDebianVersionMarker() {
        val root = createTempDirectory("pm-debver").toFile()
        File(root, "etc").mkdirs()
        File(root, "etc/debian_version").writeText("12.5\n")
        assertEquals("apt", PackageManagerRegistry.forRootfs(root)!!.id)
        root.deleteRecursively()
    }

    @Test
    fun dnfFallsBackToYumOnlyWhenYumIsTheShippedBinary() {
        val root = createTempDirectory("pm-yum").toFile()
        File(root, "etc").mkdirs()
        File(root, "etc/os-release").writeText("ID=centos\n")
        // Neither binary shipped → stays dnf (registry's canonical answer).
        assertEquals("dnf", PackageManagerRegistry.forRootfsWithFallback(root)!!.id)
        // Only yum shipped (CentOS 7 style) → yum.
        File(root, "usr/bin").mkdirs()
        File(root, "usr/bin/yum").writeText("#!/bin/sh\n")
        assertEquals("yum", PackageManagerRegistry.forRootfsWithFallback(root)!!.id)
        // Both shipped → dnf wins.
        File(root, "usr/bin/dnf").writeText("#!/bin/sh\n")
        assertEquals("dnf", PackageManagerRegistry.forRootfsWithFallback(root)!!.id)
        root.deleteRecursively()
    }

    @Test
    fun yumFallbackNeverAppliesToNonRpmDistros() {
        val root = createTempDirectory("pm-apt-yum").toFile()
        File(root, "etc").mkdirs()
        File(root, "etc/os-release").writeText("ID=debian\n")
        File(root, "usr/bin").mkdirs()
        File(root, "usr/bin/yum").writeText("#!/bin/sh\n")
        assertEquals("apt", PackageManagerRegistry.forRootfsWithFallback(root)!!.id)
        root.deleteRecursively()
    }

    @Test
    fun minimalDistrosExposeNoAutomaticUpdateFlow() {
        val minimal = mapOf(
            "gentoo" to "emerge", "nixos" to "nix", "guix" to "guix",
            "openwrt" to "opkg", "slackware" to "none"
        )
        for ((distro, pmId) in minimal) {
            val pm = PackageManagerRegistry.forDistro(distro)!!
            assertEquals(pmId, pm.id)
            assertNull("minimal distro $distro must not auto-update", pm.updateCmd)
            assertTrue("$distro must be flagged minimal", pm.minimal)
        }
        // Slackware is tarball-only: no pm commands at all.
        val none = PackageManagerRegistry.forDistro("slackware")!!
        assertNull(none.installCmd)
        assertNull(none.removeCmd)
        assertNull(none.tinyPkg)
    }

    @Test
    fun binaryDistrosExposeNonInteractiveUpdateAndInstallCommands() {
        val binaryDistros = listOf(
            "debian", "ubuntu", "fedora", "centos", "archlinux", "manjaro", "artix",
            "alpine", "opensuse", "opensuse-tumbleweed", "void"
        )
        for (distro in binaryDistros) {
            val pm = PackageManagerRegistry.forDistro(distro)!!
            assertNotNull("updateCmd for $distro", pm.updateCmd)
            assertNotNull("installCmd for $distro", pm.installCmd)
            assertNotNull("removeCmd for $distro", pm.removeCmd)
            assertFalse("$distro is not minimal", pm.minimal)
            val install = pm.installCmd!!
            val nonInteractive = install.contains("-y") ||
                install.contains("--noconfirm") ||
                install.contains("--non-interactive") ||
                // apk(1) never prompts — it is non-interactive by design.
                pm.id == "apk"
            assertTrue(
                "installCmd for $distro must be non-interactive: $install",
                nonInteractive
            )
        }
    }

    @Test
    fun pacmanCommandsMatchArchConventions() {
        val pacman = PackageManagerRegistry.forDistro("archlinux")!!
        assertEquals("pacman -Syu --noconfirm", pacman.updateCmd)
        assertEquals("pacman -S --needed --noconfirm", pacman.installCmd)
        assertEquals("pacman -Rns --noconfirm", pacman.removeCmd)
    }

    @Test
    fun firefoxPackageNamesPerPackageManager() {
        assertEquals("firefox", PackageManagerRegistry.firefoxPkg("apt"))
        assertEquals("MozillaFirefox", PackageManagerRegistry.firefoxPkg("zypper"))
        assertEquals("www-client/firefox", PackageManagerRegistry.firefoxPkg("emerge"))
        assertEquals("nixos.firefox", PackageManagerRegistry.firefoxPkg("nix"))
        assertNull(PackageManagerRegistry.firefoxPkg("opkg"))
        assertNull(PackageManagerRegistry.firefoxPkg("none"))
        assertNull(PackageManagerRegistry.firefoxPkg("bogus"))
    }

    @Test
    fun registryEntriesAreSharedInstancesNotCopies() {
        // forDistro must hand out the shared PmInfo so callers can compare by
        // identity (the yum fallback relies on `pm === DNF`).
        assertTrue(PackageManagerRegistry.forDistro("fedora") === PackageManagerRegistry.DNF)
        assertTrue(PackageManagerRegistry.forDistro("void") === PackageManagerRegistry.XBPS)
    }
}
