package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Artix glibc repair script content: db refresh before the glibc/base install,
 * non-interactive + overwrite flags, exit-code propagation, and the
 * pacman.conf [system]/[world] detection path (no artix-release file).
 */
class ArtixGlibcRepairScriptContentTest {

    @Test
    fun scriptRefreshesDatabasesBeforeInstallingGlibc() {
        val script = artixGlibcRepairScript()
        val refreshIdx = script.indexOf("pacman -Syy")
        val installIdx = script.indexOf("pacman -S ")
        assertTrue("must run pacman -Syy", refreshIdx >= 0)
        assertTrue("must run pacman -S for glibc/base", installIdx >= 0)
        assertTrue(
            "db refresh must precede the glibc install",
            refreshIdx < installIdx
        )
    }

    @Test
    fun scriptIsNonInteractiveAndPropagatesExitCode() {
        val script = artixGlibcRepairScript()
        assertTrue(script.startsWith("set +e"))
        assertTrue(script.contains("command -v pacman"))
        assertTrue("install must be non-interactive", script.contains("--noconfirm"))
        assertTrue("upgrades must not die on partial-download timeouts", script.contains("--disable-download-timeout"))
        assertTrue("pacman -Syy failure must abort", script.contains("pacman -Syy --noconfirm --noprogressbar --disable-download-timeout || exit 1"))
        assertTrue("glibc install failure must propagate", script.contains("exit \$ec"))
        assertTrue(script.contains("ec=\$?"))
    }

    @Test
    fun scriptIsDeterministicForIdempotentGeneration() {
        assertEquals(artixGlibcRepairScript(), artixGlibcRepairScript())
    }

    @Test
    fun repairNeededViaPacmanConfRepoSections() {
        val root = createTempDirectory("artix-conf-repair").toFile()
        try {
            File(root, "etc").mkdirs()
            File(root, "etc/pacman.conf").writeText("[options]\n[system]\n[world]\n")
            assertTrue(needsArtixGlibcRepair(root))
            val stamp = File(root, ARTIX_GLIBC_REPAIR_STAMP)
            stamp.parentFile?.mkdirs()
            stamp.writeText("ok\n")
            assertFalse(needsArtixGlibcRepair(root))
        } finally {
            root.deleteRecursively()
        }
    }
}
