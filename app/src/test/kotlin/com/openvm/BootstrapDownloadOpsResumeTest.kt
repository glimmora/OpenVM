package com.openvm

import com.openvm.bootstrap.BootstrapDownloadOps
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Collections
import kotlin.io.path.createTempDirectory

/**
 * Resume / completeness decisions in [BootstrapDownloadOps] — the pure logic
 * behind ".tmp" continuation and short-stream detection, plus end-to-end
 * resume behaviour against a local HTTP server that speaks byte ranges.
 */
class BootstrapDownloadOpsResumeTest {

    private val ops = BootstrapDownloadOps(
        downloadOverallProgress = { it },
        downloadBandStart = { 0 }
    )

    // ── Local range server ───────────────────────────────────────────────────
    // Serves ASSET (100 bytes). Range requests get 206 slices (or 416 when the
    // offset lies past the end), plain GETs get the whole body. Every request's
    // Range header is recorded so tests can prove a resume *continued* the
    // ".tmp" instead of silently restarting from byte 0.
    //
    // Implemented on a raw ServerSocket: the Android unit-test compile
    // classpath cannot see the jdk.httpserver module (com.sun.*).
    private class TinyRangeServer(
        private val ignoreRanges: Boolean = false,
        private val failFirstResume: Boolean = false
    ) : AutoCloseable {
        val asset = ByteArray(100) { it.toByte() }
        val rangeHeaders: MutableList<String?> = Collections.synchronizedList(mutableListOf())
        private val serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private var failedOnce = false
        private val thread = Thread({ serve() }, "tiny-range-server").apply {
            isDaemon = true
            start()
        }

        val url: String get() = "http://127.0.0.1:${serverSocket.localPort}/asset.bin"

        private fun serve() {
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    break
                }
                try {
                    socket.use { handle(it) }
                } catch (_: IOException) {
                    // Client hung up mid-response — nothing to assert on.
                }
            }
        }

        private fun handle(socket: Socket) {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
            var range: String? = null
            reader.readLine() ?: return // request line
            while (true) {
                val header = reader.readLine() ?: break
                if (header.isEmpty()) break
                if (header.startsWith("Range:", ignoreCase = true)) {
                    range = header.substringAfter(':').trim()
                }
            }
            rangeHeaders.add(range)

            val status: String
            val extraHeaders = StringBuilder()
            val body: ByteArray
            when {
                ignoreRanges -> {
                    status = "200 OK"
                    body = asset
                }
                range == null -> {
                    status = "200 OK"
                    extraHeaders.append("Accept-Ranges: bytes\r\n")
                    body = asset
                }
                failFirstResume && range == "bytes=40-" && !failedOnce -> {
                    // Network drop mid-install: transient server error (once).
                    failedOnce = true
                    status = "503 Service Unavailable"
                    body = ByteArray(0)
                }
                else -> {
                    val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                    val endToken = range.substringAfter('-')
                    if (start >= asset.size) {
                        // Range Not Satisfiable — the kept ".tmp" is longer than the asset.
                        status = "416 Range Not Satisfiable"
                        extraHeaders.append("Content-Range: bytes */${asset.size}\r\n")
                        body = ByteArray(0)
                    } else {
                        val end = if (endToken.isBlank()) asset.size - 1 else endToken.toInt().coerceAtMost(asset.size - 1)
                        status = "206 Partial Content"
                        extraHeaders.append("Content-Range: bytes $start-$end/${asset.size}\r\n")
                        body = asset.copyOfRange(start, end + 1)
                    }
                }
            }
            val response = "HTTP/1.1 $status\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Connection: close\r\n" +
                extraHeaders +
                "\r\n"
            val out = socket.getOutputStream()
            out.write(response.toByteArray(Charsets.ISO_8859_1))
            out.write(body)
            out.flush()
        }

        override fun close() {
            serverSocket.close()
        }
    }

    private class RecordingCallback : Bootstrap.BootstrapCallback {
        val downloads = mutableListOf<String>()
        override fun onProgress(message: String) {}
        override fun onDownloadProgress(fileName: String, progress: Int, current: Long, total: Long) {
            downloads.add("$fileName:$progress")
        }
        override fun onChoiceRequired(step: Bootstrap.SetupStep, choices: List<Bootstrap.Choice>) {}
        override fun onInputRequired(step: Bootstrap.SetupStep, title: String, hint: String) {}
        override fun onSuccess() {}
        override fun onError(error: String) {}
    }

    private var server: TinyRangeServer? = null
    private var dir: File? = null

    @Before
    fun setUp() {
        dir = createTempDirectory("openvm-resume").toFile()
    }

    @After
    fun tearDown() {
        server?.close()
        dir?.deleteRecursively()
    }

    private fun startServer(handler: TinyRangeServer): String {
        server = handler
        return handler.url
    }

    // ── Pure decisions ───────────────────────────────────────────────────────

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
    fun rangeNotSatisfiableOnlyForResumeOffset() {
        // 416 to a resume request = stale ".tmp" → discard + restart from 0.
        assertTrue(ops.isStaleTmpRangeResponse(responseCode = 416, resumeFrom = 150L))
        // A plain GET never sent a Range header; a 416 there is a real error.
        assertFalse(ops.isStaleTmpRangeResponse(responseCode = 416, resumeFrom = 0L))
        // Normal resume / server-ignored-Range responses are not "stale".
        assertFalse(ops.isStaleTmpRangeResponse(responseCode = 206, resumeFrom = 40L))
        assertFalse(ops.isStaleTmpRangeResponse(responseCode = 200, resumeFrom = 40L))
        assertFalse(ops.isStaleTmpRangeResponse(responseCode = 503, resumeFrom = 40L))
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

    // ── End-to-end against the local range server ────────────────────────────

    @Test
    fun interruptedDownloadContinuesTmpWithRangeRequestInsteadOfRestarting() {
        val handler = TinyRangeServer()
        val url = startServer(handler)
        val out = File(dir, "asset.bin")
        val tmp = File(dir, "asset.bin.tmp")
        // A previous attempt died with the first 40 bytes on disk, plus a sparse
        // ".mtmp" orphan from an even earlier parallel attempt.
        tmp.writeBytes(handler.asset.copyOfRange(0, 40))
        File(dir, "asset.bin.mtmp").writeBytes(ByteArray(16))

        val callback = RecordingCallback()
        ops.downloadFileMultiThreaded(url, out, callback)

        assertArrayEquals(handler.asset, out.readBytes())
        assertFalse("finalized .tmp must be gone", tmp.exists())
        assertFalse("orphan .mtmp must not outlive a non-parallel run", File(dir, "asset.bin.mtmp").exists())
        // Probe (bytes=0-0) then exactly one resume from the kept offset — never a
        // plain full GET, which would mean the download restarted from scratch.
        assertEquals(listOf("bytes=0-0", "bytes=40-"), handler.rangeHeaders.toList())
        assertTrue(callback.downloads.any { it.endsWith(":100") })
    }

    @Test
    fun completeTmpIsFinalizedAfterProbeWithoutDownloadingTheBody() {
        val handler = TinyRangeServer()
        val url = startServer(handler)
        val out = File(dir, "asset.bin")
        val tmp = File(dir, "asset.bin.tmp")
        // Every byte already on disk from an attempt that died before the rename.
        tmp.writeBytes(handler.asset)

        ops.downloadFileMultiThreaded(url, out, RecordingCallback())

        assertArrayEquals(handler.asset, out.readBytes())
        assertFalse(tmp.exists())
        // Only the 1-byte probe — no body request, no resume.
        assertEquals(listOf("bytes=0-0"), handler.rangeHeaders.toList())
    }

    @Test
    fun overlongTmpIsDeletedAndRestarted() {
        val handler = TinyRangeServer()
        val url = startServer(handler)
        val out = File(dir, "asset.bin")
        val tmp = File(dir, "asset.bin.tmp")
        // 150 stale bytes for a 100-byte asset — longer than content-length.
        tmp.writeBytes(ByteArray(150) { 0x7F })

        ops.downloadFileMultiThreaded(url, out, RecordingCallback())

        assertArrayEquals(handler.asset, out.readBytes())
        assertFalse(tmp.exists())
        // Probe, then the RESTART decision issued a fresh full GET.
        assertEquals(listOf("bytes=0-0", null), handler.rangeHeaders.toList())
    }

    @Test
    fun rangeRejectedWith416DiscardsStaleTmpAndRestartsFromZero() {
        val handler = TinyRangeServer()
        val url = startServer(handler)
        val out = File(dir, "asset.bin")
        val tmp = File(dir, "asset.bin.tmp")
        // Direct single-stream path: the resume offset is sent before any size is
        // known, so a stale ".tmp" is only detected by the 416 answer.
        tmp.writeBytes(ByteArray(150) { 0x7F })

        ops.downloadFile(url, out, null)

        assertArrayEquals(handler.asset, out.readBytes())
        assertFalse("stale .tmp must be discarded, not kept for the next retry", tmp.exists())
        assertEquals(listOf("bytes=150-", null), handler.rangeHeaders.toList())
    }

    @Test
    fun serverIgnoringRangeRestartsFromZeroWithoutDuplicatingBytes() {
        val handler = TinyRangeServer(ignoreRanges = true)
        val url = startServer(handler)
        val out = File(dir, "asset.bin")
        val tmp = File(dir, "asset.bin.tmp")
        tmp.writeBytes(handler.asset.copyOfRange(0, 40))

        ops.downloadFile(url, out, null)

        // 40 kept + 100 full would be a corrupt 140-byte file; must be the asset.
        assertEquals(100, out.readBytes().size.toLong())
        assertArrayEquals(handler.asset, out.readBytes())
        assertFalse(tmp.exists())
        // Single request: the 200 answer restarts the stream inline (Range ignored,
        // body re-read from byte 0 on the same connection) — no second plain GET.
        assertEquals(listOf("bytes=40-"), handler.rangeHeaders.toList())
    }

    @Test
    fun keptTmpSurvivesAFailedAttemptForTheNextRetry() {
        val handler = TinyRangeServer(failFirstResume = true)
        val url = startServer(handler)
        val out = File(dir, "asset.bin")
        val tmp = File(dir, "asset.bin.tmp")
        tmp.writeBytes(handler.asset.copyOfRange(0, 40))

        var firstError: Exception? = null
        try {
            ops.downloadFileMultiThreaded(url, out, RecordingCallback())
        } catch (e: Exception) {
            firstError = e
        }
        // The failed resume must not throw away the bytes that are already on disk.
        assertTrue("transient HTTP failure must surface", firstError is Exception)
        assertFalse(out.exists())
        assertTrue(tmp.exists())
        assertEquals(40L, tmp.length())

        // Retry continues from the kept offset (not from 0) and completes.
        ops.downloadFileMultiThreaded(url, out, RecordingCallback())
        assertArrayEquals(handler.asset, out.readBytes())
        assertFalse(tmp.exists())
        assertEquals(
            listOf("bytes=0-0", "bytes=40-", "bytes=0-0", "bytes=40-"),
            handler.rangeHeaders.toList()
        )
    }

    @Test
    fun orphanPartFileIsDroppedOnSingleStreamPath() {
        val handler = TinyRangeServer(ignoreRanges = true)
        val url = startServer(handler)
        val out = File(dir, "asset.bin")
        val mtmp = File(dir, "asset.bin.mtmp")
        mtmp.writeBytes(ByteArray(16))

        ops.downloadFileMultiThreaded(url, out, RecordingCallback())

        assertArrayEquals(handler.asset, out.readBytes())
        assertFalse(mtmp.exists())
        // Probe, then one plain GET for the single-stream body (server has no ranges).
        assertEquals(listOf("bytes=0-0", null), handler.rangeHeaders.toList())
    }
}
