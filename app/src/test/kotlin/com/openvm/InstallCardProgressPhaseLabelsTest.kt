package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Phase-style download labels in [InstallCardProgress]: install phases must
 * never surface MB totals; real downloads must.
 */
class InstallCardProgressPhaseLabelsTest {

    private val oneMb = 1024L * 1024L

    @Test
    fun finalizingIsPhaseStyleAndKeepsPhaseText() {
        val p = InstallCardProgress()
        p.applyHighLevelMessage("Installing container v1.0.0")
        p.applyDownloadProgress("Finalizing", 95, -1L, -1L)
        assertEquals(95, p.percent)
        assertEquals("", p.downloading)
        assertEquals(-1L, p.downloadCurrentBytes)
        assertEquals(-1L, p.downloadTotalBytes)
        // Phase text survives — the card keeps the human step label.
        val (msg, pct) = p.buildMessageAndPercent()
        assertEquals("Installing container v1.0.0", msg)
        assertEquals(95, pct)
    }

    @Test
    fun imageCachedAndVerifyingArePhaseStyle() {
        val p = InstallCardProgress()
        p.applyDownloadProgress("Image cached (v1.0.0)", 70, 251550799L, 251550799L)
        assertEquals("", p.downloading)
        assertEquals(-1L, p.downloadTotalBytes)
        p.applyDownloadProgress("Verifying (v1.0.0)", 72, -1L, -1L)
        assertEquals("", p.downloading)
    }

    @Test
    fun installingLabelShowsPhaseWithoutSize() {
        val p = InstallCardProgress()
        p.applyDownloadProgress("Installing (v1.0.0)", 76, -1L, -1L)
        assertEquals(76, p.percent)
        assertEquals("Installing (v1.0.0)", p.downloading)
        // Install phases are not file bytes — no MB may be appended.
        assertFalse(p.downloading.contains("MB"))
        assertEquals(-1L, p.downloadCurrentBytes)
        assertEquals(-1L, p.downloadTotalBytes)
    }

    @Test
    fun staleDownloadSizeIsDroppedWhenPhaseLabelArrives() {
        val p = InstallCardProgress()
        p.applyDownloadProgress("Downloading (v1.0.0)", 50, 50 * oneMb, 100 * oneMb)
        assertEquals("50/100 MB", p.downloading.substringAfter(": "))
        // Next tick is the (non phase-style) install phase: bytes must reset.
        p.applyDownloadProgress("Installing (v1.0.0)", 76, -1L, -1L)
        assertEquals(-1L, p.downloadCurrentBytes)
        assertEquals(-1L, p.downloadTotalBytes)
        assertFalse(p.downloading.contains("MB"))
    }

    @Test
    fun realDownloadKeepsSizeLabel() {
        val p = InstallCardProgress()
        p.applyDownloadProgress("Downloading (v1.0.0)", 42, 42 * oneMb, 100 * oneMb)
        assertEquals("Downloading (v1.0.0): 42/100 MB", p.downloading)
        assertEquals(42 * oneMb, p.downloadCurrentBytes)
        assertEquals(100 * oneMb, p.downloadTotalBytes)
    }

    @Test
    fun smallFilesDoNotShowSubMegabyteSizes() {
        val p = InstallCardProgress()
        p.applyDownloadProgress("Downloading (v1.0.0)", 90, 900_000L, 1_000_000L)
        assertEquals("Downloading (v1.0.0)", p.downloading)
    }

    @Test
    fun servicePhaseLabelsNeverShowSize() {
        for (label in listOf("System Setup", "Finalizing", "Complete", "Resume", "Catalog", "DE Convert")) {
            assertFalse(
                "showsDownloadSize($label) must be false",
                InstallCardProgress.showsDownloadSize(label, 999_999_999L, 999_999_999L)
            )
        }
        assertFalse(InstallCardProgress.showsDownloadSize("Image cached (v1.0.0)", 5L * oneMb, 1L))
        assertFalse(InstallCardProgress.showsDownloadSize("Verifying (v1.0.0)", 5L * oneMb, 1L))
        assertFalse(InstallCardProgress.showsDownloadSize("Installing (v1.0.0)", 5L * oneMb, 1L))
    }

    @Test
    fun indeterminatePercentMapsToZeroForCardBar() {
        val p = InstallCardProgress()
        p.applyHighLevelMessage("Fetching container catalog…")
        val (msg, pct) = p.buildMessageAndPercent()
        assertEquals("Fetching container catalog…", msg)
        // No download percent yet → card bar shows a deterministic 0%, not -1.
        assertEquals(0, pct)
    }

    @Test
    fun hydrateFromServiceHandlesDashStorageSuffix() {
        val p = InstallCardProgress()
        p.hydrateFromService(80, "Installing (v1.0.0) - Storage: 5GB free")
        assertEquals(80, p.percent)
        assertEquals("Installing (v1.0.0)", p.phase)
        assertEquals("", p.downloading)
    }

    @Test
    fun hydrateFromServiceDownloadsStripPercentAndKeepSize() {
        val p = InstallCardProgress()
        p.hydrateFromService(42, "Downloading (v1.0.0): 42% · 320/780 MB | Storage: 5GB free")
        assertEquals(42, p.percent)
        assertEquals("Downloading (v1.0.0): 320/780 MB", p.downloading)
        assertFalse(p.downloading.contains("%"))
    }
}
