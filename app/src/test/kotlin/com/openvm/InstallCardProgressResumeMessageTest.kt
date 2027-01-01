package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The install pipeline's "Resume" marker ([InstallCardProgress.RESUME_MARKER])
 * advances the card bar but must never be read as a bare status word: the card
 * shows either the specific resume phase line or a friendly fallback.
 */
class InstallCardProgressResumeMessageTest {

    @Test
    fun markerOnFreshCardBecomesFriendlyStatus() {
        val p = InstallCardProgress()
        // App was killed with the service: the specific phase broadcast was missed
        // and the card still holds its generic startup line.
        p.applyDownloadProgress(InstallCardProgress.RESUME_MARKER, 90, 90, 100)
        assertEquals(90, p.percent)
        assertEquals("", p.downloading)
        assertEquals(-1L, p.downloadCurrentBytes)
        assertEquals(-1L, p.downloadTotalBytes)
        val (msg, pct) = p.buildMessageAndPercent()
        assertEquals("Resuming interrupted install…", msg)
        assertEquals(90, pct)
    }

    @Test
    fun markerKeepsTheSpecificResumePhaseText() {
        val p = InstallCardProgress()
        p.applyHighLevelMessage("✓ Extracted image found — resuming finalize only")
        p.applyDownloadProgress(InstallCardProgress.RESUME_MARKER, 90, 90, 100)
        assertEquals("✓ Extracted image found — resuming finalize only", p.buildMessageAndPercent().first)

        val legacy = InstallCardProgress()
        legacy.applyHighLevelMessage("Resuming interrupted install (Extracting rootfs)…")
        legacy.applyDownloadProgress(InstallCardProgress.RESUME_MARKER, 48, 48, 100)
        assertEquals(
            "Resuming interrupted install (Extracting rootfs)…",
            legacy.buildMessageAndPercent().first
        )
        assertEquals(48, legacy.percent)
    }

    @Test
    fun markerNeverShowsPhaseStyleBytesOrInlinePercent() {
        val p = InstallCardProgress()
        p.applyHighLevelMessage("Starting setup...")
        p.applyDownloadProgress(InstallCardProgress.RESUME_MARKER, 90, 90, 100)
        val (msg, _) = p.buildMessageAndPercent()
        assertFalse(msg, msg.contains("MB"))
        assertFalse(msg, msg.contains("%"))
        assertFalse(InstallCardProgress.showsDownloadSize(InstallCardProgress.RESUME_MARKER, 900L * 1024 * 1024, 1L))
    }

    @Test
    fun markerReplacesEveryGenericStartupLine() {
        for (generic in listOf("", "Starting setup...", "Starting setup…", "Initializing…", "Setup in progress…")) {
            val p = InstallCardProgress()
            p.applyHighLevelMessage(generic)
            p.applyDownloadProgress(InstallCardProgress.RESUME_MARKER, 90, 90, 100)
            assertEquals("phase=[$generic]", "Resuming interrupted install…", p.buildMessageAndPercent().first)
        }
    }

    @Test
    fun laterRealPhaseOverwritesTheFallback() {
        val p = InstallCardProgress()
        p.applyDownloadProgress(InstallCardProgress.RESUME_MARKER, 90, 90, 100)
        p.applyHighLevelMessage("Finishing setup…")
        assertEquals("Finishing setup…", p.buildMessageAndPercent().first)
    }

    @Test
    fun hydrateFromServiceMapsBareMarkerToFriendlyStatus() {
        val p = InstallCardProgress()
        p.hydrateFromService(48, InstallCardProgress.RESUME_MARKER)
        assertEquals(48, p.percent)
        assertEquals(InstallCardProgress.RESUME_STATUS, p.phase)
        assertEquals("", p.downloading)
    }
}
