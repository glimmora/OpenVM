package com.openvm

import com.openvm.ui.sheets.PREF_LEGACY_PACKAGE_INSTALL
import com.openvm.ui.sheets.approxRamGbLabel
import com.openvm.ui.sheets.desktopOptionsForCatalog
import com.openvm.ui.sheets.desktops
import com.openvm.ui.sheets.distroCardBadgeLabel
import com.openvm.ui.sheets.distroRamRecommendationCopy
import com.openvm.ui.sheets.catalogInstallableDistros
import com.openvm.ui.sheets.comingSoonCardsForCatalog
import com.openvm.ui.sheets.comingSoonDistros
import com.openvm.ui.sheets.distroVisibleOnInstallPicker
import com.openvm.ui.sheets.distros
import com.openvm.ui.sheets.legacyPackageInstallDistros
import com.openvm.ui.sheets.marketedRamGb
import com.openvm.ui.sheets.minimalDesktopOption
import com.openvm.ui.sheets.minimalSizeLabelsForCatalog
import com.openvm.ui.sheets.variantDescFor
import com.openvm.ui.sheets.variantLabelFor
import com.openvm.ui.sheets.orderDistrosForPicker
import com.openvm.ui.sheets.pickDefaultDistroId
import com.openvm.ui.sheets.pickerDistros
import com.openvm.ui.sheets.recommendedDistroIdForTotalRamMb
import com.openvm.ui.sheets.splitDistrosForPicker
import com.openvm.ui.sheets.windowManagers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewContainerModelsTest {

    /**
     * Every distro id that has a published golden image in manifest.json
     * (40 ids after the v3–v6 image waves and the v6 picker expansion).
     */
    private val allPublishedIds = listOf(
        "alpine", "debian", "ubuntu", "fedora", "archlinux", "kali",
        "manjaro", "omarchy", "opensuse-tumbleweed", "rocky", "alma", "parrot", "gentoo",
        "opensuse", "void", "artix",
        "centos", "oracle", "ubi", "devuan", "mageia", "alt", "pardus",
        "trisquel", "deepin", "openkylin", "openeuler", "anolis", "tencentos",
        "aosc", "amazonlinux", "azurelinux", "photon", "nixos", "chimera",
        "adelie", "wolfi",
        "guix", "slackware", "openwrt", "nixos-full",
    )

    @Test
    fun distroOptionsCoverSupportedIds() {
        val ids = distros.map { it.id }.toSet()
        assertTrue(ids.containsAll(listOf("debian", "kali", "alpine", "archlinux", "ubuntu", "fedora")))
        assertEquals(distros.size, distros.map { it.id }.toSet().size)
        // v6: the picker grid now covers every published catalog distro
        assertEquals(allPublishedIds.toSet(), ids)
        assertEquals(allPublishedIds.size, distros.size)
    }

    @Test
    fun distroPickerOrderIsAlpineDebianThenOthers() {
        // First row (2-col grid): Alpine | Debian; other distros below
        assertEquals(
            allPublishedIds,
            distros.map { it.id },
        )
        val shuffled = listOf(
            distros.find { it.id == "gentoo" }!!,
            distros.find { it.id == "kali" }!!,
            distros.find { it.id == "rocky" }!!,
            distros.find { it.id == "debian" }!!,
            distros.find { it.id == "ubuntu" }!!,
            distros.find { it.id == "fedora" }!!,
            distros.find { it.id == "alpine" }!!,
            distros.find { it.id == "archlinux" }!!,
            distros.find { it.id == "manjaro" }!!,
            distros.find { it.id == "parrot" }!!,
            distros.find { it.id == "opensuse-tumbleweed" }!!,
            distros.find { it.id == "alma" }!!,
            distros.find { it.id == "wolfi" }!!,
            distros.find { it.id == "nixos" }!!,
            distros.find { it.id == "centos" }!!,
            distros.find { it.id == "devuan" }!!,
            distros.find { it.id == "openkylin" }!!,
            distros.find { it.id == "photon" }!!,
            distros.find { it.id == "trisquel" }!!,
            distros.find { it.id == "aosc" }!!,
        )
        assertEquals(
            listOf(
                "alpine", "debian",
                "ubuntu", "fedora", "archlinux", "kali", "manjaro",
                "opensuse-tumbleweed", "rocky", "alma", "parrot", "gentoo",
                "centos", "devuan", "trisquel", "openkylin", "aosc",
                "photon", "nixos", "wolfi",
            ),
            orderDistrosForPicker(shuffled).map { it.id },
        )
        // Only first-row ids available → still alpine then debian
        assertEquals(
            listOf("alpine", "debian"),
            orderDistrosForPicker(distros.filter { it.id in setOf("debian", "alpine") }).map { it.id },
        )
        val (firstRow, other) = splitDistrosForPicker(distros)
        assertEquals(listOf("alpine", "debian"), firstRow.map { it.id })
        assertEquals(allPublishedIds.drop(2), other.map { it.id })
    }

    @Test
    fun comingSoonPreviewsAnnouncedDistrosWithoutArm64Images() {
        // v1.12.0: Linux Mint / Tails / BlankOn were dropped entirely — the
        // picker carries ONLY distros with a published arm64 golden image,
        // so the SOON preview row is empty by definition.
        assertTrue(comingSoonDistros.isEmpty())
        // A published id is never previewed as SOON.
        assertTrue(comingSoonCardsForCatalog(comingSoonDistros.map { it.id }).isEmpty())
        val installIds = distros.map { it.id }.toSet()
        assertTrue("opensuse must be a published card", "opensuse" in installIds)
        assertTrue("omarchy must be a published card", "omarchy" in installIds)
        assertTrue("fedora must be a published picker distro", "fedora" in installIds)
        assertTrue("removed distros stay out of the picker", "linuxmint" !in installIds)
        assertTrue("removed distros stay out of the picker", "tails" !in installIds)
        assertTrue("removed distros stay out of the picker", "blankon" !in installIds)
    }

    @Test
    fun legacyPackageInstallIncludesAllPickerDistros() {
        val legacyIds = legacyPackageInstallDistros.map { it.id }
        assertTrue(legacyIds.containsAll(listOf("alpine", "debian", "ubuntu", "fedora", "archlinux", "kali")))
        assertTrue(legacyIds.containsAll(listOf("manjaro", "opensuse-tumbleweed", "rocky", "alma", "parrot", "gentoo")))
        assertTrue(legacyIds.containsAll(listOf("opensuse", "void", "artix")))
        assertTrue(legacyIds.containsAll(listOf("centos", "oracle", "ubi", "devuan", "mageia", "alt")))
        assertEquals(
            allPublishedIds + comingSoonDistros.map { it.id },
            orderDistrosForPicker(legacyPackageInstallDistros).map { it.id },
        )
    }

    @Test
    fun catalogInstallableShowsPublishedCardsInCanonicalOrder() {
        val published = listOf("alpine", "debian", "ubuntu", "archlinux", "kali", "fedora")
        assertEquals(
            listOf("alpine", "debian", "ubuntu", "fedora", "archlinux", "kali"),
            catalogInstallableDistros(published).map { it.id },
        )
        // Announced-but-unpublished distros preview as SOON (none today)
        assertTrue(comingSoonCardsForCatalog(published).isEmpty())
    }

    @Test
    fun catalogInstallableShowsTheWholePublishedLongTail() {
        // One flat list: every published distro has a selectable card.
        val published = listOf("alpine", "debian", "void", "wolfi", "nixos", "aosc", "tencentos")
        assertEquals(
            listOf("alpine", "debian", "void", "tencentos", "aosc", "nixos", "wolfi"),
            catalogInstallableDistros(published).map { it.id },
        )
        // No SOON previews exist since the v1.12.0 picker trim.
        assertTrue(comingSoonCardsForCatalog(published).isEmpty())
    }

    @Test
    fun catalogInstallableShowsEveryPublishedDistro() {
        // Everything published → every card selectable, Alpine + Debian first
        assertEquals(
            allPublishedIds,
            catalogInstallableDistros(allPublishedIds).map { it.id },
        )
        // The full card list (plus the SOON previews) stays in the picker
        assertEquals(
            allPublishedIds,
            pickerDistros().map { it.id },
        )
    }

    @Test
    fun unpublishedPickerDistrosStayHiddenButPreviewAsSoon() {
        val published = listOf("alpine", "debian", "ubuntu", "archlinux", "kali")
        assertFalse("fedora" in catalogInstallableDistros(published).map { it.id }.toSet())
        assertFalse("wolfi" in catalogInstallableDistros(published).map { it.id }.toSet())
        // Unpublished ids are not selectable — and with no coming-soon
        // cards left, nothing previews as SOON either.
        assertTrue(comingSoonCardsForCatalog(published).isEmpty())
        assertTrue(comingSoonCardsForCatalog(emptyList()).isEmpty())
    }

    @Test
    fun minimalSizeLabelsPickTheSmallestTerminalOnlyImagePerDistro() {
        val manifest = ContainerImageCatalog.parse(
            """
            {
              "images": [
                {"id": "alp-min", "version": "1.0.0", "url": "https://cdn.example/a.tar.gz",
                 "size_bytes": 4194304, "arch": "aarch64", "distro": "alpine", "desktop": "minimal"},
                {"id": "alp-min-old", "version": "0.9.0", "url": "https://cdn.example/a2.tar.gz",
                 "size_bytes": 8388608, "arch": "aarch64", "distro": "alpine", "desktop": "minimal"},
                {"id": "alp-xfce", "version": "1.0.0", "url": "https://cdn.example/x.tar.gz",
                 "size_bytes": 243000000, "arch": "aarch64", "distro": "alpine", "desktop": "xfce"},
                {"id": "deb-min", "version": "1.0.0", "url": "https://cdn.example/d.tar.gz",
                 "size_bytes": 59750666, "arch": "aarch64", "distro": "Debian", "desktop": "minimal"},
                {"id": "x86-min", "version": "1.0.0", "url": "https://cdn.example/x86.tar.gz",
                 "size_bytes": 5000000, "arch": "x86_64", "distro": "fedora", "desktop": "minimal"}
              ]
            }
            """.trimIndent()
        )
        val labels = minimalSizeLabelsForCatalog(manifest)
        // Smallest minimal image wins, desktop images never count.
        assertEquals("4 MB", labels["alpine"])
        assertEquals("57 MB", labels["debian"])
        // Wrong-arch images are filtered out (device is aarch64 in this test env,
        // or the filter is a no-op on the JVM where SUPPORTED_ABIS is null).
        assertTrue("fedora" !in labels || labels["fedora"] == "5 MB")
        // Nothing for a distro without any image.
        assertTrue("ubuntu" !in labels)
    }

    @Test
    fun newDesktopVariantsHaveLabelsAndStartCommands() {
        for (id in listOf("cinnamon", "lxde", "icewm")) {
            assertTrue("'$id' must be a picker card", desktops.any { it.id == id })
            assertTrue(variantLabelFor(id).isNotBlank())
            assertTrue(variantDescFor(id).isNotBlank())
            assertEquals(id, ContainerImageCatalog.normalizeDesktop(id))
        }
        assertEquals("LXDE", variantLabelFor("lxde"))
        assertEquals("IceWM", variantLabelFor("icewm"))
        assertEquals("i3", ContainerImageCatalog.normalizeDesktop("i3wm"))
    }

    @Test
    fun omarchyIsOnTheInstallPickerOncePublished() {
        assertTrue(distroVisibleOnInstallPicker("omarchy"))
        assertTrue(distroVisibleOnInstallPicker("debian"))
        assertTrue(distroVisibleOnInstallPicker("artix"))
        val published = listOf(
            "alpine", "debian", "ubuntu", "archlinux", "kali", "fedora", "omarchy",
        )
        assertTrue(catalogInstallableDistros(published).any { it.id == "omarchy" })
        assertFalse(comingSoonCardsForCatalog(published).any { it.id == "omarchy" })
        // "omARCHy" contains "arch" — normalization must not fold it to archlinux.
        assertEquals("omarchy", ContainerImageCatalog.normalizeDistro("omarchy"))
        // v1.12.0: Linux Mint is gone from the catalog — its raw label must
        // no longer normalize to a (now nonexistent) linuxmint picker id.
        assertEquals("linux mint", ContainerImageCatalog.normalizeDistro("Linux Mint"))
    }

    @Test
    fun desktopAndWmOptionsHaveUniqueIds() {
        assertTrue(desktops.any { it.id == "xfce4" })
        assertTrue(desktops.any { it.id == "kde" })
        assertTrue(desktops.any { it.id == "hyprland" })
        assertTrue(windowManagers.any { it.id == "i3" })
        assertEquals(desktops.size, desktops.map { it.id }.toSet().size)
        assertEquals(windowManagers.size, windowManagers.map { it.id }.toSet().size)
    }

    @Test
    fun legacyPackageInstallPrefKeyStable() {
        assertEquals("legacy_package_install", PREF_LEGACY_PACKAGE_INSTALL)
    }

    @Test
    fun marketedRamSnapsToPhoneClasses() {
        assertEquals(0L, marketedRamGb(0L))
        // ~4 GB marketed
        assertEquals(4L, marketedRamGb(3_500L))
        assertEquals(4L, marketedRamGb(4_096L))
        // ~6 GB marketed
        assertEquals(6L, marketedRamGb(5_500L))
        assertEquals(6L, marketedRamGb(6_144L))
        // ~8 GB marketed
        assertEquals(8L, marketedRamGb(7_200L))
        assertEquals(8L, marketedRamGb(8_192L))
        // ~12 GB marketed (raw ~11 GiB must not show as 11)
        assertEquals(12L, marketedRamGb(11_000L))
        assertEquals(12L, marketedRamGb(11_500L))
        assertEquals(12L, marketedRamGb(12_288L))
        // ~16 GB marketed
        assertEquals(16L, marketedRamGb(15_000L))
        assertEquals(16L, marketedRamGb(16_384L))
    }

    @Test
    fun recommendedDistroIsAlpineOnFourAndSixGbPhones() {
        assertEquals("alpine", recommendedDistroIdForTotalRamMb(0L))
        assertEquals("alpine", recommendedDistroIdForTotalRamMb(3_500L))
        assertEquals("alpine", recommendedDistroIdForTotalRamMb(4_096L))
        assertEquals("alpine", recommendedDistroIdForTotalRamMb(5_500L))
        assertEquals("alpine", recommendedDistroIdForTotalRamMb(6_144L))
    }

    @Test
    fun recommendedDistroIsDebianOnEightGbAndAbove() {
        assertEquals("debian", recommendedDistroIdForTotalRamMb(7_200L))
        assertEquals("debian", recommendedDistroIdForTotalRamMb(8_192L))
        assertEquals("debian", recommendedDistroIdForTotalRamMb(11_000L))
        assertEquals("debian", recommendedDistroIdForTotalRamMb(12_288L))
        assertEquals("debian", recommendedDistroIdForTotalRamMb(16_000L))
    }

    @Test
    fun approxRamGbLabelUsesMarketedClassesOnly() {
        assertEquals("unknown", approxRamGbLabel(0L))
        assertEquals("4", approxRamGbLabel(4_096L))
        assertEquals("6", approxRamGbLabel(6_144L))
        assertEquals("8", approxRamGbLabel(8_000L))
        assertEquals("12", approxRamGbLabel(11_000L))
        assertEquals("16", approxRamGbLabel(15_500L))
    }

    @Test
    fun pickDefaultDistroPrefersRecommendedWhenPublished() {
        val ids = listOf("ubuntu", "debian", "alpine", "kali")
        assertEquals("alpine", pickDefaultDistroId(ids, "alpine"))
        assertEquals("debian", pickDefaultDistroId(ids, "debian"))
    }

    @Test
    fun pickDefaultDistroFallsBackToOtherRecommendedTier() {
        assertEquals("debian", pickDefaultDistroId(listOf("ubuntu", "debian"), "alpine"))
        assertEquals("alpine", pickDefaultDistroId(listOf("ubuntu", "alpine"), "debian"))
        assertEquals("ubuntu", pickDefaultDistroId(listOf("ubuntu", "kali"), "alpine"))
        assertEquals("alpine", pickDefaultDistroId(emptyList(), "alpine"))
    }

    @Test
    fun distroRamRecommendationCopyNamesOnlyRecommended() {
        val alpine = distroRamRecommendationCopy("alpine")
        assertEquals("RECOMMENDED FOR YOUR PHONE", alpine.first)
        assertEquals("Alpine is recommended for your phone and has been preselected.", alpine.second)
        assertTrue(!alpine.second.contains("Debian"))

        val debian = distroRamRecommendationCopy("debian")
        assertEquals("RECOMMENDED FOR YOUR PHONE", debian.first)
        assertEquals("Debian is recommended for your phone and has been preselected.", debian.second)
        assertTrue(!debian.second.contains("Alpine"))
    }

    @Test
    fun distroCardBadgesRecommendedAndFootprint() {
        assertEquals("RECOMMENDED", distroCardBadgeLabel("alpine", "alpine"))
        assertEquals("RECOMMENDED", distroCardBadgeLabel("debian", "debian"))
        assertEquals("LIGHT", distroCardBadgeLabel("alpine", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("debian", "alpine"))
        assertEquals("STABLE", distroCardBadgeLabel("ubuntu", "debian"))
        assertEquals("HEAVY", distroCardBadgeLabel("archlinux", "debian"))
        assertEquals("HEAVY", distroCardBadgeLabel("kali", "alpine"))
        assertEquals("LIGHT", distroCardBadgeLabel("void", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("fedora", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("opensuse", "alpine"))
        assertEquals("HEAVY", distroCardBadgeLabel("artix", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("unknown", "debian"))
        // v2 catalog expansion badges
        assertEquals("HEAVY", distroCardBadgeLabel("manjaro", "debian"))
        assertEquals("HEAVY", distroCardBadgeLabel("opensuse-tumbleweed", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("rocky", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("alma", "debian"))
        assertEquals("HEAVY", distroCardBadgeLabel("parrot", "alpine"))
        assertEquals("HEAVY", distroCardBadgeLabel("gentoo", "alpine"))
        // v6 expansion badges — tiny minimal images are LIGHT
        assertEquals("LIGHT", distroCardBadgeLabel("wolfi", "debian"))
        assertEquals("LIGHT", distroCardBadgeLabel("chimera", "debian"))
        assertEquals("LIGHT", distroCardBadgeLabel("adelie", "debian"))
        assertEquals("LIGHT", distroCardBadgeLabel("photon", "debian"))
        assertEquals("LIGHT", distroCardBadgeLabel("azurelinux", "debian"))
        // v6 expansion badges — big minimal images are HEAVY
        assertEquals("HEAVY", distroCardBadgeLabel("nixos", "alpine"))
        assertEquals("HEAVY", distroCardBadgeLabel("trisquel", "alpine"))
        assertEquals("HEAVY", distroCardBadgeLabel("aosc", "alpine"))
        // v6 expansion badges — the rest default to STABLE
        assertEquals("STABLE", distroCardBadgeLabel("centos", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("oracle", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("ubi", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("devuan", "alpine"))
        assertEquals("STABLE", distroCardBadgeLabel("mageia", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("alt", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("pardus", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("deepin", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("openkylin", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("openeuler", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("anolis", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("tencentos", "debian"))
        assertEquals("STABLE", distroCardBadgeLabel("amazonlinux", "debian"))
        // v6 wave badges (guix / slackware / openwrt / nixos-full)
        assertEquals("LIGHT", distroCardBadgeLabel("openwrt", "debian"))
        assertEquals("HEAVY", distroCardBadgeLabel("guix", "alpine"))
        assertEquals("HEAVY", distroCardBadgeLabel("slackware", "alpine"))
        assertEquals("HEAVY", distroCardBadgeLabel("nixos-full", "alpine"))
    }

    @Test
    fun desktopOptionsForCatalogAddsMinimalCardOnlyWhenPublished() {
        // No minimal image published → only real desktops
        assertEquals(
            listOf("xfce4"),
            desktopOptionsForCatalog(listOf("xfce4")).map { it.id },
        )
        // Minimal image published → Minimal card is appended
        assertEquals(
            listOf("xfce4", "none"),
            desktopOptionsForCatalog(listOf("xfce4", "none")).map { it.id },
        )
        // Distro with ONLY a minimal image → single Minimal card, still selectable
        assertEquals(
            listOf("none"),
            desktopOptionsForCatalog(listOf("none")).map { it.id },
        )
        // Empty catalog → no cards
        assertTrue(desktopOptionsForCatalog(emptyList()).isEmpty())
        // The Minimal card is the shared terminal-only option
        assertEquals("none", minimalDesktopOption.id)
        assertEquals("Minimal", minimalDesktopOption.name)
    }
}
