package com.openvm

import com.openvm.bootstrap.BootstrapDownloadOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Resume / completeness decisions in [BootstrapDownloadOps] — the pure logic
 * behind ".tmp" continuation and short-stream detection.
 */
class BootstrapDownloadOpsResumeTest {

    private val ops = BootstrapDownloadOps(
        downloadOverallProgress = { it },
        downloadBandStart = { 0 }
    )

    @Test
    fun completeTmpFinalizes() {
        assertEquals(
            BootstrapDownloadOps.TempResumeAction.FINALIZE_TMP,
            ops.tempResumeAction(haveBytes = 100L, contentLength = 100L, rangesSupported = true)
        )
        // Range support is irrelevant when every byte is already on disk.
        assertEquals(
            BootstrapDownloadOps.TempResumeAction.FINALIZE_TMP,
            ops.tempResumeAction(haveBytes = 100L, contentLength = 100L, rangesSupported = false)
        )
    }

    @Test
    fun partialTmpResumesOnlyWhenServerHonorsRanges() {
        assertEquals(
            BootstrapDownloadOps.TempResumeAction.RESUME_RANGE,
            ops.tempResumeAction(haveBytes = 40L, contentLength = 100L, rangesSupported = true)
        )
        assertEquals(
            BootstrapDownloadOps.TempResumeAction.RESTART,
            ops.tempResumeAction(haveBytes = 40L, contentLength = 100L, rangesSupported = false)
        )
    }

    @Test
    fun overlongTmpIsStaleAndMustRestart() {
        // Regression: a ".tmp" LONGER than the announced size is corrupt (e.g.
        // leftover bytes from another asset) and must never be finalized as
        // complete — the old `have >= contentLength` check renamed it through.
        assertEquals(
            BootstrapDownloadOps.TempResumeAction.RESTART,
            ops.tempResumeAction(haveBytes = 150L, contentLength = 100L, rangesSupported = true)
        )
        assertEquals(
            BootstrapDownloadOps.TempResumeAction.RESTART,
            ops.tempResumeAction(haveBytes = 150L, contentLength = 100L, rangesSupported = false)
        )
    }

    @Test
    fun unknownContentLengthCannotResume() {
        assertEquals(
            BootstrapDownloadOps.TempResumeAction.RESTART,
            ops.tempResumeAction(haveBytes = 40L, contentLength = -1L, rangesSupported = true)
        )
        assertEquals(
            BootstrapDownloadOps.TempResumeAction.RESTART,
            ops.tempResumeAction(haveBytes = 40L, contentLength = 0L, rangesSupported = true)
        )
    }

    @Test
    fun shortDownloadDetectedWhenStreamEndsEarly() {
        // Fresh stream that stopped before Content-Length.
        assertTrue(ops.isShortDownload(resumeFrom = 0L, totalRead = 99L, totalSize = 100L))
        // Exactly complete.
        assertFalse(ops.isShortDownload(resumeFrom = 0L, totalRead = 100L, totalSize = 100L))
        // Resumed stream that reached the announced total.
        assertFalse(ops.isShortDownload(resumeFrom = 50L, totalRead = 50L, totalSize = 100L))
        // Resumed stream that stopped one byte short.
        assertTrue(ops.isShortDownload(resumeFrom = 50L, totalRead = 49L, totalSize = 100L))
        // Unknown total (chunked / no Content-Length) — never flagged.
        assertFalse(ops.isShortDownload(resumeFrom = 0L, totalRead = 5L, totalSize = -1L))
        assertFalse(ops.isShortDownload(resumeFrom = 0L, totalRead = 5L, totalSize = 0L))
    }

    @Test
    fun fileSha256MatchesKnownVectors() {
        val dir = createTempDirectory("sha256").toFile()
        try {
            val empty = File(dir, "empty.bin").apply { writeBytes(ByteArray(0)) }
            assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                ops.fileSha256(empty)
            )
            val abc = File(dir, "abc.bin").apply { writeText("abc") }
            assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                ops.fileSha256(abc)
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}
