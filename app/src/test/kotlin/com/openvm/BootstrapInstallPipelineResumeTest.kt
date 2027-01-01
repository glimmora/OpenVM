package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Interruption-recovery decisions in the install pipelines: free-space
 * preflights (with credit for a kept ".tmp") and the legacy extract resume
 * gate that keeps a half-extracted rootfs from being treated as complete.
 */
class BootstrapInstallPipelineResumeTest {

    private val mb = 1024L * 1024L

    // ── Free-space preflight ─────────────────────────────────────────────────

    @Test
    fun downloadRequiresMissingBytesPlusExtractWorkspace() {
        // Fresh download of a 100 MB image: archive + ~3× extract workspace.
        assertEquals(400L * mb, downloadFreeBytesRequired(archiveBytes = 100L * mb))
    }

    @Test
    fun downloadPreflightCreditsBytesKeptInInterruptedTmp() {
        // 40 MB already in the ".tmp" → only the remaining 60 MB + 3× workspace.
        assertEquals(360L * mb, downloadFreeBytesRequired(archiveBytes = 100L * mb, keptTmpBytes = 40L * mb))
        // A stale ".tmp" longer than the asset is restarted, so it earns at most
        // a full archive's worth of credit (requirement never drops below 3×).
        assertEquals(300L * mb, downloadFreeBytesRequired(archiveBytes = 100L * mb, keptTmpBytes = 150L * mb))
        // Negative garbage never inflates the requirement.
        assertEquals(400L * mb, downloadFreeBytesRequired(archiveBytes = 100L * mb, keptTmpBytes = -5L))
    }

    @Test
    fun unknownImageSizeFallsBackToFlatFloor() {
        assertEquals(UNKNOWN_IMAGE_FREE_BYTES, downloadFreeBytesRequired(archiveBytes = 0L))
        assertEquals(UNKNOWN_IMAGE_FREE_BYTES, downloadFreeBytesRequired(archiveBytes = -1L, keptTmpBytes = 40L * mb))
        assertEquals(2L * 1024 * mb, UNKNOWN_IMAGE_FREE_BYTES)
    }

    @Test
    fun extractRequiresThreeTimesArchiveOnDisk() {
        assertEquals(300L * mb, extractFreeBytesRequired(archiveBytes = 100L * mb))
        assertEquals(UNKNOWN_IMAGE_FREE_BYTES, extractFreeBytesRequired(archiveBytes = 0L))
        assertEquals(UNKNOWN_IMAGE_FREE_BYTES, extractFreeBytesRequired(archiveBytes = -1L))
    }

    @Test
    fun shortageMessageNamesRequiredVsAvailableAndNextStep() {
        val msg = freeSpaceShortageMessage(requiredBytes = 400L * mb, usableBytes = 100L * mb)
        assertTrue(msg, msg.contains("Need ~400 MB"))
        assertTrue(msg, msg.contains("have 100 MB"))
        assertTrue(msg, msg.contains("Free up space"))
        // Full disk / unknown usable must not print a negative or crash.
        val full = freeSpaceShortageMessage(requiredBytes = 400L * mb, usableBytes = 0L)
        assertTrue(full, full.contains("have 0 MB"))
        assertTrue(freeSpaceShortageMessage(400L * mb, -1L).contains("have 0 MB"))
    }

    // ── Legacy extract resume gate ───────────────────────────────────────────

    @Test
    fun processDeathMidExtractReRunsExtractEvenIfRootfsLooksPresent() {
        // EXTRACT_ROOTFS is written BEFORE extraction starts: a restart with that
        // checkpoint must re-extract — never skip to DNS/GUI on a half tree.
        assertTrue(
            legacyNeedsRootfsExtract(
                lastPhase = Bootstrap.InstallPhase.EXTRACT_ROOTFS,
                hasExtractedRootfs = false
            )
        )
        // etc/os-release may land early in the archive; the checkpoint still
        // says the extract was running, so it is re-run for a clean slate.
        assertTrue(
            legacyNeedsRootfsExtract(
                lastPhase = Bootstrap.InstallPhase.EXTRACT_ROOTFS,
                hasExtractedRootfs = true
            )
        )
    }

    @Test
    fun freshOrDownloadingCheckpointExtractsWhenNoRootfs() {
        assertTrue(
            legacyNeedsRootfsExtract(
                lastPhase = Bootstrap.InstallPhase.NOT_STARTED,
                hasExtractedRootfs = false
            )
        )
        assertTrue(
            legacyNeedsRootfsExtract(
                lastPhase = Bootstrap.InstallPhase.DOWNLOAD_ROOTFS,
                hasExtractedRootfs = false
            )
        )
        // Rootfs vanished after a later checkpoint → extract again, do not run
        // DNS / install script against nothing.
        assertTrue(
            legacyNeedsRootfsExtract(
                lastPhase = Bootstrap.InstallPhase.RUN_INSTALL_SCRIPT,
                hasExtractedRootfs = false
            )
        )
    }

    @Test
    fun finishedExtractCheckpointWithCompleteRootfsSkipsExtract() {
        assertFalse(
            legacyNeedsRootfsExtract(
                lastPhase = Bootstrap.InstallPhase.SETUP_DNS,
                hasExtractedRootfs = true
            )
        )
        assertFalse(
            legacyNeedsRootfsExtract(
                lastPhase = Bootstrap.InstallPhase.RUN_INSTALL_SCRIPT,
                hasExtractedRootfs = true
            )
        )
        // Pre-existing rootfs without a checkpoint is kept (no wipe + re-extract).
        assertFalse(
            legacyNeedsRootfsExtract(
                lastPhase = Bootstrap.InstallPhase.NOT_STARTED,
                hasExtractedRootfs = true
            )
        )
    }
}
