package com.openvm

import com.openvm.ui.sheets.DistroFamily
import com.openvm.ui.sheets.availableDistroFamilies
import com.openvm.ui.sheets.distroFamilyFor
import com.openvm.ui.sheets.filterDistrosForSearch
import com.openvm.ui.sheets.distros
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Step-1 picker search + package-family chips (v1.13.0): family mapping and
 * the combined name/id/desc filter stay pure and unit-testable.
 */
class DistroPickerSearchTest {

    @Test
    fun familiesFollowPackageManagerLineage() {
        // Debian lineage: Kali/Parrot are Debian, not "security" families
        assertEquals(DistroFamily.DEBIAN, distroFamilyFor("debian"))
        assertEquals(DistroFamily.DEBIAN, distroFamilyFor("ubuntu"))
        assertEquals(DistroFamily.DEBIAN, distroFamilyFor("kali"))
        assertEquals(DistroFamily.DEBIAN, distroFamilyFor("parrot"))
        // Arch lineage: Manjaro + Omarchy + Artix
        assertEquals(DistroFamily.ARCH, distroFamilyFor("archlinux"))
        assertEquals(DistroFamily.ARCH, distroFamilyFor("manjaro"))
        assertEquals(DistroFamily.ARCH, distroFamilyFor("omarchy"))
        assertEquals(DistroFamily.ARCH, distroFamilyFor("artix"))
        // RPM: Fedora/Rocky/Alma/CentOS/UBI + the cloud RPMs
        assertEquals(DistroFamily.RPM, distroFamilyFor("fedora"))
        assertEquals(DistroFamily.RPM, distroFamilyFor("rocky"))
        assertEquals(DistroFamily.RPM, distroFamilyFor("ubi"))
        assertEquals(DistroFamily.RPM, distroFamilyFor("amazonlinux"))
        // SUSE: Leap + Tumbleweed
        assertEquals(DistroFamily.SUSE, distroFamilyFor("opensuse"))
        assertEquals(DistroFamily.SUSE, distroFamilyFor("opensuse-tumbleweed"))
        // Alpine/apk/musl
        assertEquals(DistroFamily.ALPINE, distroFamilyFor("alpine"))
        assertEquals(DistroFamily.ALPINE, distroFamilyFor("wolfi"))
        assertEquals(DistroFamily.ALPINE, distroFamilyFor("chimera"))
        // Independent: source-based / own package managers
        assertEquals(DistroFamily.INDEPENDENT, distroFamilyFor("gentoo"))
        assertEquals(DistroFamily.INDEPENDENT, distroFamilyFor("void"))
        assertEquals(DistroFamily.INDEPENDENT, distroFamilyFor("nixos"))
        assertEquals(DistroFamily.INDEPENDENT, distroFamilyFor("slackware"))
    }

    @Test
    fun unknownDistroIdsFallBackToIndependent() {
        assertEquals(DistroFamily.INDEPENDENT, distroFamilyFor("plan9"))
        assertEquals(DistroFamily.INDEPENDENT, distroFamilyFor(""))
    }

    @Test
    fun everyKnownPickerDistroHasExplicitOrFallbackFamily() {
        // Every card resolves to a family and at least 5 of the 6 buckets
        // have members in the current 41-card catalogue.
        val families = distros.map { distroFamilyFor(it.id) }.toSet()
        assertTrue(families.size >= 5)
        assertTrue(families.contains(DistroFamily.DEBIAN))
        assertTrue(families.contains(DistroFamily.ARCH))
        assertTrue(families.contains(DistroFamily.RPM))
        assertTrue(families.contains(DistroFamily.ALPINE))
    }

    @Test
    fun availableFamiliesOnlyListBucketsWithCards() {
        val subset = distros.filter { it.id in setOf("debian", "ubuntu", "kali") }
        assertEquals(listOf(DistroFamily.DEBIAN), availableDistroFamilies(subset))
        // Full catalogue lists families in enum order
        val all = availableDistroFamilies(distros)
        assertEquals(DistroFamily.entries.filter { it in all }, all)
    }

    @Test
    fun blankQueryAndNoFamilyReturnsOptionsUnchanged() {
        assertEquals(distros, filterDistrosForSearch(distros, "", null))
        assertEquals(distros, filterDistrosForSearch(distros, "   ", null))
    }

    @Test
    fun searchMatchesNameIdAndDescriptionCaseInsensitively() {
        // id match
        assertEquals(
            listOf("archlinux"),
            filterDistrosForSearch(distros, "archlinux", null).map { it.id }
        )
        // name match (case-insensitive)
        val byName = filterDistrosForSearch(distros, "OPENSUSE TW", null)
        assertEquals(listOf("opensuse-tumbleweed"), byName.map { it.id })
        // desc match ("Rolling" appears in several descs)
        val rolling = filterDistrosForSearch(distros, "rolling", null)
        assertTrue(rolling.map { it.id }.containsAll(listOf("archlinux", "opensuse-tumbleweed")))
    }

    @Test
    fun familyChipNarrowsToThatFamilyOnly() {
        val arch = filterDistrosForSearch(distros, "", DistroFamily.ARCH)
        assertEquals(
            setOf("archlinux", "manjaro", "omarchy", "artix"),
            arch.map { it.id }.toSet()
        )
        val suse = filterDistrosForSearch(distros, "", DistroFamily.SUSE)
        assertEquals(setOf("opensuse", "opensuse-tumbleweed"), suse.map { it.id }.toSet())
    }

    @Test
    fun searchAndFamilyCombine() {
        // "suse" within DEBIAN family: no overlap → empty
        assertTrue(filterDistrosForSearch(distros, "suse", DistroFamily.DEBIAN).isEmpty())
        // "opensuse" within SUSE family: both cards
        assertEquals(
            setOf("opensuse", "opensuse-tumbleweed"),
            filterDistrosForSearch(distros, "opensuse", DistroFamily.SUSE).map { it.id }.toSet()
        )
    }

    @Test
    fun gibberishQueryReturnsEmptyList() {
        assertTrue(filterDistrosForSearch(distros, "zzzznotadistro", null).isEmpty())
    }
}
