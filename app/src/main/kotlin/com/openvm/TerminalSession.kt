package com.openvm

import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.compose.ui.text.AnnotatedString
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

class TerminalSession(
    val id: String,
    var title: String,
    val prootPath: String,
    val args: Array<String>,
    val env: Array<String>,
    private val terminalBridge: TerminalBridge,
    var onSessionUpdated: (() -> Unit)? = null,
    var currentDir: String = "",
    /** Container this session runs in (null = legacy default rootfs). Kept on
     *  the session so Home cards can bind Stop/running state to the RIGHT
     *  container even when the global activeContainerId was lost (process
     *  death) — the old fallback picked the first installed container and
     *  pinned "Terminal running" + Stop to the wrong card. */
    val containerId: String? = null
) {
    var ptyFd: Int = -1
    var ptyPfd: ParcelFileDescriptor? = null
    var ptyOutputStream: FileOutputStream? = null
    var ptyInputStream: FileInputStream? = null
    var isRunning = false
    var isCommandRunning = false
    var wasAtBottomBeforeUpdate = true
    val emulator = TerminalEmulator()
    var linesInScrollbackInUi = 0
    var charWidthPx: Int = 0
    var charHeightPx: Int = 0
    var shellPid: Int = 0
        private set
    var exitStatus: Int? = null
        private set

    /** True when the proot/shell spawn failed — session wants its tab closed by the controller. */
    @Volatile
    var spawnFailed = false
        private set

    /** Human-readable spawn failure reason (null unless [spawnFailed]). */
    @Volatile
    var spawnFailureReason: String? = null
        private set

    /**
     * Fired ~[SPAWN_FAILURE_CLOSE_MS] after a spawn failure. The controller
     * (owner of tabs/error dialog) should close this session's tab here.
     * Read [spawnFailed] / [spawnFailureReason] for the error state.
     */
    var onSpawnFailed: (() -> Unit)? = null

    @Volatile
    var appearance: GuestTerminalAppearance.Resolved? = null

    init {
        emulator.onResponse = { response -> write(response) }
        emulator.onBell = { /* host may hook later */ }
    }

    var scrollbackTextLength = 0
    private var readerThread: Thread? = null
    private var writerThread: Thread? = null
    private var waiterThread: Thread? = null
    private val processToTerminal = TerminalByteQueue(64 * 1024)
    private val terminalToProcess = TerminalByteQueue(4096)
    private val mainHandler = MainHandler()

    private val hasPendingUpdate = AtomicBoolean(false)
    private val UI_UPDATE_FAST_MS = 33L
    private val UI_UPDATE_SLOW_MS = 100L
    private val HEAVY_OUTPUT_BYTES_PER_SEC = 64 * 1024
    private var lastUpdateTime = 0L
    private var pendingUpdateRunnable: Runnable? = null
    private var bytesInWindow = 0
    private var windowStartMs = 0L

    class RenderedState(
        val content: CharSequence,
        val lines: List<AnnotatedString>,
        val cursorLine: Int,
        val scrollbackSize: Int,
        val cursorX: Int,
        val cursorY: Int,
        val isAlternateBuffer: Boolean,
        val isCursorVisible: Boolean,
        val promptLineText: String,
        val isMouseReportingEnabled: Boolean = false,
        val applicationCursorKeys: Boolean = false,
        val bracketedPaste: Boolean = false,
        val reverseVideo: Boolean = false,
        val cursorShape: TerminalCursorShape = TerminalCursorShape.BLOCK,
        val screenRows: Int = 24,
        val screenCols: Int = 80
    )

    @Volatile
    var renderedState: RenderedState? = null
        private set

    private var lastGoodTui: PublishedTuiFrame? = null
    private var tuiHoldFlushRunnable: Runnable? = null
    private var spawnFailureRunnable: Runnable? = null
    private val TUI_HOLD_FLUSH_MS = 1800L

    fun start() {
        var failure: String? = null
        try {
            val hostCwd = File(prootPath).parent ?: "/"
            val pidOut = intArrayOf(0)
            val rows = emulator.rows.coerceAtLeast(1)
            val cols = emulator.cols.coerceAtLeast(1)
            val xpixel = cols * charWidthPx.coerceAtLeast(0)
            val ypixel = rows * charHeightPx.coerceAtLeast(0)
            ptyFd = terminalBridge.spawnShell(
                prootPath, hostCwd, args, env, pidOut, rows, cols, xpixel, ypixel
            )
            shellPid = pidOut[0]
            if (ptyFd != -1) {
                try {
                    terminalBridge.setPtyUtf8Mode(ptyFd)
                } catch (_: Throwable) {
                }
                ptyPfd = ParcelFileDescriptor.adoptFd(ptyFd)
                ptyOutputStream = FileOutputStream(ptyPfd!!.fileDescriptor)
                ptyInputStream = FileInputStream(ptyPfd!!.fileDescriptor)
                isRunning = true
                startIoThreads()
            } else {
                failure = "proot launcher spawn returned -1"
            }
        } catch (e: Exception) {
            Log.e("TerminalSession", "Failed to start session $id", e)
            failure = e.message ?: e.javaClass.simpleName
        }
        if (failure != null) {
            handleSpawnFailure(failure)
        }
    }

    /**
     * A failed spawn used to leave a silent, empty terminal tab. Now we
     * (1) Log.e with full container/launcher context, (2) push a readable
     * banner into the emulator buffer (same write pattern as the
     * [MSG_PROCESS_EXITED] path) so the user sees WHY, and (3) mark
     * [spawnFailed] so the controller can close the tab / error dialog after
     * [SPAWN_FAILURE_CLOSE_MS] via [onSpawnFailed].
     */
    private fun handleSpawnFailure(reason: String) {
        isRunning = false
        spawnFailed = true
        spawnFailureReason = reason
        val rootfsHint = args.firstOrNull { it.startsWith("/") } ?: "?"
        Log.e(
            "TerminalSession",
            "Shell spawn failed: session=$id proot=$prootPath rootfs=$rootfsHint " +
                "args=${args.joinToString(" ")} reason=$reason"
        )
        val banner = buildString {
            append("\r\n\u001B[1;31m[OpenVM] Failed to start this terminal!\u001B[0m\r\n")
            append("  reason : ").append(reason).append("\r\n")
            append("  proot  : ").append(prootPath).append("\r\n")
            append("  rootfs : ").append(rootfsHint).append("\r\n")
            append("\u001B[90mThis tab closes itself shortly — see logcat tag 'TerminalSession'.\u001B[0m\r\n")
        }
        try {
            emulator.write(banner)
        } catch (_: Throwable) {
        }
        renderSnapshot()
        onSessionUpdated?.invoke()
        cancelSpawnFailureClose()
        val runnable = Runnable {
            spawnFailureRunnable = null
            if (spawnFailed) onSpawnFailed?.invoke()
        }
        spawnFailureRunnable = runnable
        mainHandler.postDelayed(runnable, SPAWN_FAILURE_CLOSE_MS)
    }

    private fun cancelSpawnFailureClose() {
        spawnFailureRunnable?.let { mainHandler.removeCallbacks(it) }
        spawnFailureRunnable = null
    }

    /**
     * Kill the WHOLE guest process group. The launcher child calls setsid()
     * before exec (terminal.cpp), so its pid doubles as the process-group id:
     * kill(-pid, SIGKILL) reaches every descendant (shells, TUIs, daemons
     * forked inside proot) instead of orphaning them when only the launcher
     * pid dies. Fallbacks cover a rejected group kill (stale pgid edge):
     * direct pid kill via JNI, then Os.kill. The waiter thread still reaps
     * the direct child via waitpid.
     */
    private fun killProcessGroup(pid: Int) {
        var killed = false
        try {
            killed = terminalBridge.killProcess(-pid, OsConstants.SIGKILL) == 0
        } catch (_: Throwable) {
        }
        if (!killed) {
            try {
                terminalBridge.killProcess(pid, OsConstants.SIGKILL)
            } catch (_: Throwable) {
                try {
                    Os.kill(pid, OsConstants.SIGKILL)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun currentUiIntervalMs(): Long {
        val now = System.currentTimeMillis()
        if (windowStartMs == 0L || now - windowStartMs > 1000L) {
            windowStartMs = now
            bytesInWindow = 0
        }
        return if (bytesInWindow >= HEAVY_OUTPUT_BYTES_PER_SEC) {
            UI_UPDATE_SLOW_MS
        } else {
            UI_UPDATE_FAST_MS
        }
    }

    private fun renderSnapshot() {
        try {
            synchronized(emulator) {
                val lines = renderLinesLocked()
                val isAlt = emulator.isAlternateBuffer
                val scrollbackSize = if (isAlt) 0 else emulator.getScrollbackSize()
                val liveCursorY = emulator.cursorY
                val cursorLine = if (isAlt) liveCursorY else scrollbackSize + liveCursorY
                val previousTui = lastGoodTui
                val unhealthy = isAlt &&
                    TuiFrameHealth.isCollapsedOrSunk(
                        previous = previousTui,
                        newLines = lines,
                        newRows = emulator.rows,
                        newCols = emulator.cols
                    )
                if (unhealthy && previousTui != null) {
                    renderedState = RenderedState(
                        content = "",
                        lines = previousTui.lines,
                        cursorLine = previousTui.cursorY,
                        scrollbackSize = 0,
                        cursorX = previousTui.cursorX,
                        cursorY = previousTui.cursorY,
                        isAlternateBuffer = true,
                        isCursorVisible = previousTui.isCursorVisible,
                        promptLineText = "",
                        isMouseReportingEnabled = emulator.isMouseReportingEnabled,
                        applicationCursorKeys = emulator.applicationCursorKeys,
                        bracketedPaste = emulator.bracketedPaste,
                        reverseVideo = emulator.reverseVideo,
                        cursorShape = emulator.cursorShape,
                        screenRows = previousTui.rows,
                        screenCols = previousTui.cols
                    )
                    return
                }
                if (isAlt) {
                    lastGoodTui = PublishedTuiFrame(
                        lines = lines,
                        rows = emulator.rows,
                        cols = emulator.cols,
                        isAlternateBuffer = true,
                        cursorX = emulator.cursorX,
                        cursorY = liveCursorY,
                        isCursorVisible = emulator.isCursorVisible
                    )
                    cancelTuiHoldFlush()
                } else {
                    lastGoodTui = null
                    cancelTuiHoldFlush()
                }
                renderedState = RenderedState(
                    content = "",
                    lines = lines,
                    cursorLine = cursorLine,
                    scrollbackSize = scrollbackSize,
                    cursorX = emulator.cursorX,
                    cursorY = liveCursorY,
                    isAlternateBuffer = isAlt,
                    isCursorVisible = emulator.isCursorVisible,
                    promptLineText = emulator.getLineText(liveCursorY),
                    isMouseReportingEnabled = emulator.isMouseReportingEnabled,
                    applicationCursorKeys = emulator.applicationCursorKeys,
                    bracketedPaste = emulator.bracketedPaste,
                    reverseVideo = emulator.reverseVideo,
                    cursorShape = emulator.cursorShape,
                    screenRows = emulator.rows,
                    screenCols = emulator.cols
                )
            }
        } catch (oom: OutOfMemoryError) {
            Log.w("TerminalSession", "OOM rendering session $id; dropping frame")
            try {
                System.gc()
            } catch (_: Throwable) {
            }
        }
    }

    private fun armTuiHoldFlush() {
        cancelTuiHoldFlush()
        val runnable = Runnable {
            lastGoodTui = null
            renderSnapshot()
            onSessionUpdated?.invoke()
        }
        tuiHoldFlushRunnable = runnable
        mainHandler.postDelayed(runnable, TUI_HOLD_FLUSH_MS)
    }

    private fun cancelTuiHoldFlush() {
        tuiHoldFlushRunnable?.let { mainHandler.removeCallbacks(it) }
        tuiHoldFlushRunnable = null
    }

    private fun renderLinesLocked(): List<AnnotatedString> {
        val scrollbackSize = if (emulator.isAlternateBuffer) 0 else emulator.getScrollbackSize()
        val totalLines = ArrayList<AnnotatedString>(scrollbackSize + emulator.rows)
        val defaultFg = emulator.defaultFg
        val reverse = emulator.reverseVideo
        val canvasBg = emulator.colorScheme.defaultBg

        if (!emulator.isAlternateBuffer) {
            for (i in 0 until scrollbackSize) {
                val line = emulator.getScrollbackLine(i)
                var cached = line.cachedPresentation as? AnnotatedString
                if (cached == null) {
                    cached = TerminalLineRender.toAnnotated(line, defaultFg, reverse, canvasBg)
                    line.cachedPresentation = cached
                }
                totalLines.add(cached)
            }
        }

        for (i in 0 until emulator.rows) {
            val line = emulator.getActiveLine(i)
            totalLines.add(TerminalLineRender.toAnnotated(line, defaultFg, reverse, canvasBg))
        }
        return totalLines
    }

    fun writeMouseEvent(col: Int, row: Int, button: Int = 0, isRelease: Boolean = false, isMotion: Boolean = false) {
        val payload = synchronized(emulator) {
            if (!emulator.isMouseReportingEnabled) {
                null
            } else {
                emulator.buildMouseEvent(col, row, button, isRelease, isMotion)
            }
        } ?: return
        write(payload)
    }

    fun writeScrollSteps(steps: Int, col: Int = 1, row: Int = 1) {
        if (steps == 0) return
        val payload = synchronized(emulator) {
            if (!emulator.shouldForwardScrollToApp) {
                null
            } else {
                emulator.buildScrollSequences(steps, col, row)
            }
        } ?: return
        if (payload.isNotEmpty()) write(payload)
    }

    fun transcriptText(): String {
        val lines = renderedState?.lines ?: return ""
        return TerminalLineRender.transcriptText(lines)
    }

    private fun scheduleUiUpdate() {
        val now = System.currentTimeMillis()
        val elapsed = now - lastUpdateTime
        val interval = currentUiIntervalMs()

        if (elapsed >= interval) {
            lastUpdateTime = now
            renderSnapshot()
            mainHandler.post {
                hasPendingUpdate.set(false)
                onSessionUpdated?.invoke()
            }
        } else if (hasPendingUpdate.compareAndSet(false, true)) {
            pendingUpdateRunnable?.let { mainHandler.removeCallbacks(it) }
            val delay = (interval - elapsed).coerceAtLeast(1L)
            val runnable = Runnable {
                renderSnapshot()
                lastUpdateTime = System.currentTimeMillis()
                hasPendingUpdate.set(false)
                onSessionUpdated?.invoke()
            }
            pendingUpdateRunnable = runnable
            mainHandler.postDelayed(runnable, delay)
        }
    }

    private fun startIoThreads() {
        val inputStream = ptyInputStream ?: return
        val outputStream = ptyOutputStream ?: return

        readerThread = Thread({
            val buffer = ByteArray(4096)
            try {
                while (isRunning) {
                    val read = inputStream.read(buffer)
                    if (read == -1) break
                    if (!processToTerminal.write(buffer, 0, read)) break
                    mainHandler.sendEmptyMessage(MSG_NEW_INPUT)
                }
            } catch (e: IOException) {
                Log.d("TerminalSession", "PTY read ended for $id: ${e.message}")
            } catch (t: Throwable) {
                Log.e("TerminalSession", "Reader crash for $id", t)
            }
        }, "TerminalReader-$id").also { it.start() }

        writerThread = Thread({
            val buffer = ByteArray(4096)
            try {
                while (true) {
                    val n = terminalToProcess.read(buffer, block = true)
                    if (n < 0) return@Thread
                    if (n == 0) continue
                    outputStream.write(buffer, 0, n)
                }
            } catch (_: IOException) {
            }
        }, "TerminalWriter-$id").also { it.start() }

        if (shellPid > 0) {
            waiterThread = Thread({
                val code = try {
                    terminalBridge.waitProcess(shellPid)
                } catch (_: Throwable) {
                    0
                }
                mainHandler.sendMessage(mainHandler.obtainMessage(MSG_PROCESS_EXITED, code))
            }, "TerminalWaiter-$id").also { it.start() }
        }
    }

    fun resize(rows: Int, cols: Int) {
        val wasAlt = synchronized(emulator) { emulator.isAlternateBuffer }
        emulator.resize(rows, cols)
        if (ptyFd != -1 && isRunning) {
            val xpixel = cols * charWidthPx
            val ypixel = rows * charHeightPx
            terminalBridge.setWindowSize(ptyFd, rows, cols, xpixel, ypixel)
        }
        if (wasAlt) {
            // Keep the last rich TUI fit-scaled until the guest redraws. Publishing
            // the locally resized (wiped / sunk) alt grid is the keyboard-open flash.
            armTuiHoldFlush()
            mainHandler.post { onSessionUpdated?.invoke() }
            return
        }
        renderSnapshot()
        mainHandler.post { onSessionUpdated?.invoke() }
    }

    fun write(data: String) {
        if (data.isEmpty() || !isRunning) return
        val bytes = data.toByteArray(StandardCharsets.UTF_8)
        terminalToProcess.write(bytes, 0, bytes.size)
    }

    fun refreshRenderedState() {
        renderSnapshot()
        mainHandler.post { onSessionUpdated?.invoke() }
    }

    /** Re-announce the current PTY size so live TUIs redraw after a theme change. */
    fun notifyPtyGeometry() {
        if (ptyFd == -1 || !isRunning) return
        val cols = emulator.cols
        val rows = emulator.rows
        val xpixel = cols * charWidthPx
        val ypixel = rows * charHeightPx
        terminalBridge.setWindowSize(ptyFd, rows, cols, xpixel, ypixel)
    }

    fun writeBytes(data: ByteArray, offset: Int = 0, length: Int = data.size) {
        if (length <= 0 || !isRunning) return
        terminalToProcess.write(data, offset, length)
    }

    fun close() {
        isRunning = false
        cancelTuiHoldFlush()
        cancelSpawnFailureClose()
        lastGoodTui = null
        pendingUpdateRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingUpdateRunnable = null
        hasPendingUpdate.set(false)
        processToTerminal.close()
        terminalToProcess.close()
        if (shellPid > 0) {
            killProcessGroup(shellPid)
        }
        try {
            ptyOutputStream?.close()
        } catch (_: Exception) {
        }
        try {
            ptyInputStream?.close()
        } catch (_: Exception) {
        }
        try {
            ptyPfd?.close()
        } catch (_: Exception) {
        }
        if (ptyPfd == null && ptyFd != -1) {
            try {
                terminalBridge.closeFd(ptyFd)
            } catch (_: Exception) {
                try {
                    ParcelFileDescriptor.adoptFd(ptyFd).close()
                } catch (_: Exception) {
                }
            }
        }
        ptyOutputStream = null
        ptyInputStream = null
        ptyPfd = null
        ptyFd = -1
        shellPid = -1
        renderedState = null
    }

    private inner class MainHandler : Handler(Looper.getMainLooper()) {
        private val receive = ByteArray(64 * 1024)
        private val decoder: CharsetDecoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        private val leftover = ByteArray(4)
        private var leftoverLen = 0
        private val outChars = CharBuffer.allocate(receive.size + 4)

        override fun handleMessage(msg: Message) {
            drainInput()
            if (msg.what == MSG_PROCESS_EXITED) {
                val code = msg.obj as? Int ?: 0
                exitStatus = code
                isRunning = false
                val desc = buildString {
                    append("\r\n[Process completed")
                    when {
                        code > 0 -> append(" (code $code)")
                        code < 0 -> append(" (signal ${-code})")
                    }
                    append(" — press Enter]")
                }
                try {
                    emulator.write(desc)
                } catch (_: Throwable) {
                }
                renderSnapshot()
                onSessionUpdated?.invoke()
                processToTerminal.close()
                terminalToProcess.close()
            }
        }

        private fun drainInput() {
            val n = processToTerminal.read(receive, block = false)
            if (n <= 0) return
            val now = System.currentTimeMillis()
            if (windowStartMs == 0L || now - windowStartMs > 1000L) {
                windowStartMs = now
                bytesInWindow = 0
            }
            bytesInWindow += n
            outChars.clear()
            val decodeBuf = if (leftoverLen == 0) {
                ByteBuffer.wrap(receive, 0, n)
            } else {
                val combined = ByteArray(leftoverLen + n)
                System.arraycopy(leftover, 0, combined, 0, leftoverLen)
                System.arraycopy(receive, 0, combined, leftoverLen, n)
                leftoverLen = 0
                ByteBuffer.wrap(combined)
            }
            decoder.decode(decodeBuf, outChars, false)
            if (decodeBuf.hasRemaining()) {
                keepIncompleteUtf8Tail(decodeBuf)
            }
            outChars.flip()
            if (outChars.hasRemaining()) {
                try {
                    emulator.write(outChars.toString())
                } catch (oom: OutOfMemoryError) {
                    Log.w("TerminalSession", "OOM feeding emulator for $id")
                }
                scheduleUiUpdate()
            }
        }

        /**
         * The decoder stops in front of a trailing partial multi-byte sequence.
         * Keep only that sequence — scanned back over continuation bytes
         * (10xxxxxx) to the last character boundary — for the next read, and
         * decode any refused prefix right now. The old code hard-clamped the
         * tail to 4 bytes, silently DROPPING the rest of a large malformed
         * burst (no U+FFFD, no log) instead of resynchronizing properly.
         */
        private fun keepIncompleteUtf8Tail(buf: ByteBuffer) {
            while (buf.hasRemaining()) {
                val remaining = buf.remaining()
                val startPos = buf.position()
                // A UTF-8 character is at most 4 bytes: 1 lead + 3 continuation
                // bytes, so the partial tail starts at the first lead byte
                // within the last 4 slots of what the decoder refused.
                var tailStart = remaining - 1
                var steps = 0
                while (tailStart > 0 && steps < 3 &&
                    (buf.get(startPos + tailStart).toInt() and 0xC0) == 0x80
                ) {
                    tailStart--
                    steps++
                }
                if (tailStart == 0) break // whole remainder is one partial sequence
                val limit = buf.limit()
                buf.limit(startPos + tailStart)
                decoder.decode(buf, outChars, false)
                buf.limit(limit)
                if (buf.position() == startPos) break // no progress — pure garbage
            }
            leftoverLen = 0
            while (buf.hasRemaining() && leftoverLen < leftover.size) {
                leftover[leftoverLen++] = buf.get()
            }
        }
    }

    companion object {
        private const val MSG_NEW_INPUT = 1
        private const val MSG_PROCESS_EXITED = 4
        private const val SPAWN_FAILURE_CLOSE_MS = 1800L
    }
}
