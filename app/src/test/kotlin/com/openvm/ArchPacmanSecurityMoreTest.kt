package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Extra ArchPacmanSecurity coverage beyond [ArchPacmanSecurityTest]:
 * preferSignedConf insertion branches, untrusted-chain HTTPS drops, and the
 * security invariant that nothing the helper generates ever weakens
 * signature checking or downgrades HTTPS.
 */
class ArchPacmanSecurityMoreTest {

    @Test
    fun preferSignedConfInsertsIntoOptionsSectionWhenLineMissing() {
        val conf = "[options]\nHoldPkg = pacman glibc\n\n[core]\nServer = x\n"
        val (next, changed) = ArchPacmanSecurity.preferSignedConf(conf)
        assertTrue(changed)
        assertTrue(
            next.contains(
                "[options]\n${ArchPacmanSecurity.SIGNED_SIGLEVEL}\n${ArchPacmanSecurity.LOCAL_SIGLEVEL}\n"
            )
        )
        assertFalse(ArchPacmanSecurity.signaturesDisabled(next))
    }

    @Test
    fun preferSignedConfPrependsWhenNoOptionsSection() {
        val conf = "[core]\nServer = x\n"
        val (next, changed) = ArchPacmanSecurity.preferSignedConf(conf)
        assertTrue(changed)
        assertTrue(next.startsWith(ArchPacmanSecurity.SIGNED_SIGLEVEL))
        assertFalse(ArchPacmanSecurity.signaturesDisabled(next))
    }

    @Test
    fun preferSignedConfAlsoNormalizesLocalFileSigLevel() {
        val conf = "[options]\nSigLevel = Optional TrustAll\nLocalFileSigLevel = Required TrustAll\n"
        val (next, changed) = ArchPacmanSecurity.preferSignedConf(conf)
        assertTrue(changed)
        assertTrue(next.contains(ArchPacmanSecurity.SIGNED_SIGLEVEL))
        assertTrue(next.contains(ArchPacmanSecurity.LOCAL_SIGLEVEL))
        assertFalse(next.contains("LocalFileSigLevel = Required TrustAll"))
        assertFalse(ArchPacmanSecurity.signaturesDisabled(next))
    }

    @Test
    fun preferSignedConfIsIdempotent() {
        val conf = "[options]\nSigLevel = Optional TrustAll\nLocalFileSigLevel = Optional\n"
        val (once, _) = ArchPacmanSecurity.preferSignedConf(conf)
        val (twice, changedTwice) = ArchPacmanSecurity.preferSignedConf(once)
        assertFalse(changedTwice)
        assertEquals(once, twice)
    }

    /**
     * Security regression: an input without any Never (active or commented)
     * must never gain one — preferSignedConf only tightens SigLevel.
     */
    @Test
    fun preferSignedConfNeverIntroducesNever() {
        val inputs = listOf(
            "",
            "[options]\n",
            "[options]\nSigLevel = Required\n",
            "[options]\nSigLevel = Optional TrustAll\nLocalFileSigLevel = Optional\n",
            "[core]\nSigLevel = PackageRequired\n"
        )
        for (conf in inputs) {
            val (next, _) = ArchPacmanSecurity.preferSignedConf(conf)
            assertFalse(
                "preferSignedConf introduced Never for input: $conf",
                next.contains("Never")
            )
            assertFalse(ArchPacmanSecurity.signaturesDisabled(next))
        }
    }

    @Test
    fun activeNeverConfigsAreLeftAlone() {
        // Documented behavior: an already-installed environment that opted into
        // unsigned packages keeps its choice — but the marker/warn path sees it.
        for (conf in listOf(
            "[options]\nSigLevel = Never\n",
            "[options]\nSigLevel = Required\nLocalFileSigLevel = Never\n"
        )) {
            assertTrue(ArchPacmanSecurity.signaturesDisabled(conf))
            val (next, changed) = ArchPacmanSecurity.preferSignedConf(conf)
            assertFalse(changed)
            assertEquals(conf, next)
        }
    }

    @Test
    fun httpsUntrustedChainHostsAreDroppedButHttpKept() {
        val httpsList = "Server = https://nj.us.mirror.archlinuxarm.org/\$arch/\$repo\n"
        assertEquals(
            ArchPacmanSecurity.defaultHttpsMirrorlist(),
            ArchPacmanSecurity.rewriteMirrorsHttps(httpsList)
        )
        val httpList = "Server = http://nj.us.mirror.archlinuxarm.org/\$arch/\$repo\n"
        val kept = ArchPacmanSecurity.rewriteMirrorsHttps(httpList)
        assertTrue(
            "http on a broken-https host stays http (packages still signature-verified)",
            kept.contains("http://nj.us.mirror.archlinuxarm.org")
        )
        assertFalse(kept.contains("https://nj.us"))
    }

    @Test
    fun rewriteNeverDowngradesHttpsToHttp() {
        val list = """
            Server = https://fl.us.mirror.archlinuxarm.org/${'$'}arch/${'$'}repo
            Server = http://ca.us.mirror.archlinuxarm.org/${'$'}arch/${'$'}repo
            Server = https://de3.mirror.archlinuxarm.org/${'$'}arch/${'$'}repo
        """.trimIndent() + "\n"
        val next = ArchPacmanSecurity.rewriteMirrorsHttps(list)
        for (line in next.lineSequence()) {
            if (line.startsWith("Server")) {
                assertFalse("rewritten list kept an http mirror: $line", line.contains("http://"))
            }
        }
        assertTrue(next.contains("https://ca.us.mirror.archlinuxarm.org"))
    }

    @Test
    fun wizardMirrorBasesAreAllHttpsAndSurviveRewrite() {
        assertTrue(ArchPacmanSecurity.WIZARD_MIRROR_BASES.isNotEmpty())
        for (base in ArchPacmanSecurity.WIZARD_MIRROR_BASES) {
            assertTrue("wizard base must be https: $base", base.startsWith("https://"))
            val list = "Server = $base/\$arch/\$repo\n"
            val next = ArchPacmanSecurity.rewriteMirrorsHttps(list)
            assertTrue("wizard base $base must survive rewrite", next.contains(base))
            assertFalse(next.contains("http://"))
        }
    }

    @Test
    fun rewritePreservesCommentsAndNonServerLines() {
        val list = """
            ## Arch Linux ARM
            #Server = https://mirror.archlinuxarm.org/${'$'}arch/${'$'}repo

            Server = https://fl.us.mirror.archlinuxarm.org/${'$'}arch/${'$'}repo
        """.trimIndent() + "\n"
        val next = ArchPacmanSecurity.rewriteMirrorsHttps(list)
        assertTrue(next.contains("## Arch Linux ARM"))
        // A commented-out GeoIP line is not a Server line — it stays a comment.
        assertTrue(next.contains("#Server = https://mirror.archlinuxarm.org"))
        assertTrue(next.contains("Server = https://fl.us.mirror.archlinuxarm.org"))
        assertFalse(next.contains("\n\n\n"))
    }

    @Test
    fun mirrorlistClassifiers() {
        assertTrue(
            ArchPacmanSecurity.isAlarmMirrorlist(
                "Server = https://fl.us.mirror.archlinuxarm.org/${'$'}arch/${'$'}repo"
            )
        )
        assertFalse(
            ArchPacmanSecurity.isAlarmMirrorlist(
                "Server = https://armtix.artixlinux.org/repos/${'$'}repo/os/${'$'}arch"
            )
        )
        assertTrue(
            ArchPacmanSecurity.looksLikeArmtixMirrorlist(
                "Server = https://armtix.artixlinux.org/repos/system/os/aarch64"
            )
        )
        assertTrue(
            ArchPacmanSecurity.looksLikeArmtixMirrorlist(
                "Server = https://repo.xdan.eu/pacman/armtix/system/os/aarch64"
            )
        )
        assertFalse(
            ArchPacmanSecurity.looksLikeArmtixMirrorlist(
                "Server = https://fl.us.mirror.archlinuxarm.org/${'$'}arch/${'$'}repo"
            )
        )
    }

    @Test
    fun artixRootfsDetectionViaPacmanConfRepos() {
        val root = createTempDirectory("artix-conf").toFile()
        try {
            assertFalse(ArchPacmanSecurity.looksArtixRootfs(root))
            File(root, "etc").mkdirs()
            File(root, "etc/pacman.conf").writeText("[options]\n[system]\n[world]\n[galaxy]\n")
            assertTrue(ArchPacmanSecurity.looksArtixRootfs(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun unsignedMarkerFileContentIsStable() {
        val root = createTempDirectory("arch-marker").toFile()
        try {
            assertFalse(ArchPacmanSecurity.hasUnsignedMarker(root))
            ArchPacmanSecurity.writeUnsignedMarker(root)
            assertTrue(ArchPacmanSecurity.hasUnsignedMarker(root))
            assertEquals(
                "unsigned\n",
                File(root, ArchPacmanSecurity.UNSIGNED_MARKER_REL).readText()
            )
            assertTrue(ArchPacmanSecurity.shouldWarnUser(root))
        } finally {
            root.deleteRecursively()
        }
    }
}
