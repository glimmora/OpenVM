package com.openvm

import com.openvm.ui.onboarding.DistroPackageTips
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Onboarding / tips persistence and guide resolution: seen-keys normalize,
 * dismissal is sticky, guides dedupe by canonical id, and unknown distros
 * never get wrong (Debian) commands.
 */
class DistroPackageTipsPrefsTest {

    @Test
    fun tipsSeenKeyNormalizesDistroId() {
        assertEquals("distro_tips_seen_debian", DistroPackageTips.tipsSeenKey("debian"))
        assertEquals("distro_tips_seen_arch-linux", DistroPackageTips.tipsSeenKey(" Arch_Linux "))
    }

    @Test
    fun tipsAreUnseenByDefault() {
        val prefs = InMemorySharedPreferences()
        assertFalse(DistroPackageTips.hasSeenTips(prefs, "debian"))
        assertFalse(DistroPackageTips.areHintsDismissed(prefs))
    }

    @Test
    fun markTipsDismissedIsStickyAndHidesHints() {
        val prefs = InMemorySharedPreferences()
        DistroPackageTips.markTipsDismissed(prefs, "debian")
        assertTrue(DistroPackageTips.hasSeenTips(prefs, "debian"))
        assertTrue(DistroPackageTips.areHintsDismissed(prefs))
        // Other distros stay unseen until dismissed themselves.
        assertFalse(DistroPackageTips.hasSeenTips(prefs, "arch"))
    }

    @Test
    fun onboardingCompletionPrefMatchesLegalDocumentsKey() {
        // LegalDocuments.hasAccepted treats a completed onboarding as accepted;
        // both objects must keep using the same preference name.
        assertEquals("onboarding_completed", DistroPackageTips.PREF_ONBOARDING_COMPLETED)
    }

    @Test
    fun guidesForNullFallsBackToPrimaryGuides() {
        val guides = DistroPackageTips.guidesFor(null)
        assertEquals(DistroPackageTips.primaryGuides().map { it.distroId }, guides.map { it.distroId })
        val empty = DistroPackageTips.guidesFor(emptyList())
        assertEquals(DistroPackageTips.primaryGuides().map { it.distroId }, empty.map { it.distroId })
    }

    @Test
    fun guidesForDedupesAliasesIntoOneGuide() {
        val guides = DistroPackageTips.guidesFor(listOf("arch", "archlinux", "ARCH"))
        assertEquals(1, guides.size)
        assertEquals("archlinux", guides.first().distroId)
    }

    @Test
    fun registryDistroGetsRealPackageManagerCommands() {
        val guide = DistroPackageTips.forDistro("void")
        assertEquals("xbps", guide.packageManager)
        assertTrue(guide.commands.any { it.command.contains("xbps-install") })
        assertFalse("must not fall back to apt", guide.commands.any { it.command.contains("apt ") })
    }

    @Test
    fun unknownDistroNeverGetsDebianCommands() {
        val guide = DistroPackageTips.forDistro("totally-unknown-distro")
        assertEquals("unknown", guide.packageManager)
        assertFalse(guide.commands.any { it.command.startsWith("sudo apt") })
        assertTrue(guide.commands.any { it.command == "htop" || it.command == "df -h" })
    }

    @Test
    fun curatedGuidesUseTheirOwnPackageManagers() {
        assertEquals("apt", DistroPackageTips.forDistro("debian").packageManager)
        assertEquals("apt", DistroPackageTips.forDistro("ubuntu").packageManager)
        assertEquals("pacman", DistroPackageTips.forDistro("arch").packageManager)
        assertEquals("apk", DistroPackageTips.forDistro("alpine").packageManager)
        assertEquals("apt", DistroPackageTips.forDistro("kali").packageManager)
    }

    @Test
    fun everyCuratedGuideOffersTheOpenCodeInstallCommand() {
        DistroPackageTips.allGuides().forEach { guide ->
            assertTrue(
                "${guide.distroId} should offer the OpenCode install command",
                guide.commands.any { it.command == DistroPackageTips.OPENCODE_INSTALL }
            )
        }
    }
}
