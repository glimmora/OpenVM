package com.openvm

import android.app.ActivityManager
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.openvm.x11.LorieView
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Process query + session rehydration after DeX disconnect / activity recreate. */

/**
 * TTL for cached `pgrep` probe results. Probing spawned a subprocess on the main
 * thread every ~3s (stats poller → updateAdapterActiveState); the UI now only
 * reads the cache and a background worker refreshes it at most every 10s per name.
 */
private const val PROCESS_PROBE_TTL_MS = 10_000L

/** Single-thread executor so probe subprocesses never run on the main thread. */
private val processProbeExecutor = Executors.newSingleThreadExecutor { r ->
    Thread(r, "openvm-proc-probe").apply { isDaemon = true }
}

/** Cached probe result per process name (running = true/false). */
private val processProbeCache = ConcurrentHashMap<String, Boolean>()

/** Last probe time (elapsedRealtime ms) per process name. */
private val processProbeTime = ConcurrentHashMap<String, Long>()

/** Process names with a probe currently in flight (dedupes concurrent probes). */
private val processProbeInFlight = ConcurrentHashMap.newKeySet<String>()

internal fun MainActivity.isUserSessionStopInProgress(): Boolean {
    return try {
        SessionLifecycleGate.isUserStopInProgress(this)
    } catch (_: Exception) {
        false
    } || try {
        isLateInit_bootstrap() && guiSessionManager.userRequestedTeardown
    } catch (_: Exception) {
        false
    }
}

internal fun MainActivity.isProcessRunning(name: String): Boolean {
    // `:x11` / `:wayland` are this app's process names. ActivityManager only —
    // `pgrep -f :x11` matches the pgrep argv (and terminal cmdlines) and then
    // Resume terminal thinks a desktop is running.
    if (isAppProcessSuffixProbe(name)) {
        return isAppProcessSuffixRunning(name)
    }
    return isProcessRunningCached(name)
}

/**
 * Cache-first process probe (audit I-05: no *repeated* `pgrep` on the main thread).
 *
 *  - Fresh cache           → return cached value.
 *  - Background + stale     → probe inline (caller is already off the main thread)
 *                            and refresh the cache for UI readers.
 *  - Main + stale, warmed   → kick a background refresh on [processProbeExecutor]
 *                            and serve the last known value — UI reads cache only.
 *  - Main + COLD (never probed this process) → probe synchronously ONCE. Session
 *    rehydration after process death/DeX recreate relies on the *first* evidence
 *    check; a blind false could clear the persisted binding for an orphaned but
 *    still-live session. One-time cost of tens of ms per name, never repeated.
 */
private fun isProcessRunningCached(name: String): Boolean {
    val now = SystemClock.elapsedRealtime()
    val fresh = processProbeTime[name]?.let { now - it <= PROCESS_PROBE_TTL_MS } == true
    if (fresh) {
        return processProbeCache[name] ?: false
    }

    if (Looper.myLooper() != Looper.getMainLooper()) {
        // Background caller (stats poller thread): probe synchronously, refresh cache.
        val result = probeProcessRunningBlocking(name)
        processProbeCache[name] = result
        processProbeTime[name] = SystemClock.elapsedRealtime()
        return result
    }

    // Main thread, cache warm but stale: never block — schedule a refresh,
    // serve the last known value.
    if (processProbeCache.containsKey(name)) {
        if (processProbeInFlight.add(name)) {
            try {
                processProbeExecutor.execute {
                    try {
                        val result = probeProcessRunningBlocking(name)
                        processProbeCache[name] = result
                        processProbeTime[name] = SystemClock.elapsedRealtime()
                    } catch (e: Exception) {
                        Log.w("ProcessProbe", "Background probe failed for $name: ${e.message}")
                    } finally {
                        processProbeInFlight.remove(name)
                    }
                }
            } catch (e: Exception) {
                processProbeInFlight.remove(name)
                Log.w("ProcessProbe", "Probe dispatch failed for $name: ${e.message}")
            }
        }
        return processProbeCache[name] ?: false
    }

    // Main thread, COLD cache: probe once so the very first liveness/evidence
    // check (session rehydrate) is accurate; afterwards the UI reads cache only.
    val result = probeProcessRunningBlocking(name)
    processProbeCache[name] = result
    processProbeTime[name] = SystemClock.elapsedRealtime()
    return result
}

/** Blocking `pgrep -f` probe with /proc fallback — worker/poller threads, or once on cold main-thread cache. */
private fun probeProcessRunningBlocking(name: String): Boolean {
    return try {
        val process = Runtime.getRuntime().exec(arrayOf("pgrep", "-f", name))
        val reader = java.io.BufferedReader(java.io.InputStreamReader(process.inputStream))
        val line = reader.readLine()
        reader.close()
        val exitCode = process.waitFor()
        exitCode == 0 && !line.isNullOrBlank()
    } catch (e: Exception) {
        try {
            val procDir = java.io.File("/proc")
            val files = procDir.listFiles()
            var running = false
            files?.forEach { file ->
                if (file.name.all { it.isDigit() }) {
                    val cmdline = java.io.File(file, "cmdline")
                    if (cmdline.exists()) {
                        val text = cmdline.readText()
                        if (text.contains(name)) {
                            running = true
                            return@forEach
                        }
                    }
                }
            }
            running
        } catch (ex: Exception) {
            false
        }
    }
}

/** True when package process `applicationId + suffix` is in the running list (e.g. `:x11`). */
internal fun MainActivity.isAppProcessSuffixRunning(suffix: String): Boolean {
    return try {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val target = packageName + suffix
        am.runningAppProcesses?.any { it.processName == target } == true
    } catch (_: Exception) {
        false
    }
}

/** Guest runtime (classic proot or tawcroot). */
internal fun MainActivity.isGuestRuntimeRunning(): Boolean {
    return isProcessRunning("libproot.so") ||
        isProcessRunning("libtawcroot.so") ||
        isProcessRunning("proot") ||
        isProcessRunning("tawcroot")
}

internal fun MainActivity.isDisplayServerRunning(): Boolean {
    return isAppProcessSuffixRunning(":x11") || isAppProcessSuffixRunning(":wayland")
}

/**
 * Evidence that a Linux session process is still running (not FGS gate alone).
 * Used after DeX disconnect / activity recreate when in-memory manager state is lost.
 */
internal fun MainActivity.hasLiveSessionEvidence(): Boolean {
    // User Stop must always win — never treat teardown remnants as a live session.
    if (isUserSessionStopInProgress()) return false
    if (!isLateInit_bootstrap()) return false
    try {
        if (guiSessionManager.isX11Started) return true
        if (guiSessionManager.isX11SessionAlive()) return true
    } catch (_: Exception) {
    }
    try {
        if (isLateInit_lorieView() && LorieView.connected()) return true
    } catch (_: Exception) {
    }
    if (isDisplayServerRunning()) return true
    if (isGuestRuntimeRunning()) return true
    // In-memory terminal tabs are resumable even if a PTY flag races briefly.
    if (terminalSessions.any { it.isRunning } || terminalSessions.isNotEmpty()) return true
    return false
}

/**
 * Ensure [activeContainerId] is set while terminal tabs still exist so Home cards
 * can match [MainViewModel.activeContainerIdState] for Resume + RAM graph.
 */
internal fun MainActivity.ensureActiveContainerIdForTerminalSessions(): String? {
    if (terminalSessions.isEmpty()) return activeContainerId
    activeContainerId?.let { return it }
    // The live sessions KNOW which container they run in (stored at spawn) —
    // prefer that. The old fallback (first installed container) pinned
    // "Terminal running" + Stop to the FIRST environment ever created even
    // when the shell belonged to a newer one.
    terminalSessions.lastOrNull { it.isRunning }?.containerId?.let {
        setActiveContainerId(it)
        Log.i("MainActivity", "Bound activeContainerId=$it from live terminal session")
        return it
    }
    terminalSessions.lastOrNull()?.containerId?.takeIf { it.isNotBlank() }?.let {
        setActiveContainerId(it)
        Log.i("MainActivity", "Bound activeContainerId=$it from terminal session (idle tab)")
        return it
    }
    val prefs = getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
    val fromPrefs = prefs.getString("active_container_id", null)
    val fromKeepAlive = try {
        SessionKeepAliveService.activeContainerId
    } catch (_: Exception) {
        null
    }
    val recovered = pickActiveContainerCandidate(
        memoryId = null,
        keepAliveId = fromKeepAlive,
        prefsId = fromPrefs
    ) ?: containerManager.getContainers().lastOrNull { it.isInstalled }?.id
    if (recovered != null) {
        setActiveContainerId(recovered)
        Log.i("MainActivity", "Bound activeContainerId=$recovered for live terminal tabs")
    }
    return recovered
}

/**
 * Rebind [activeContainerId] when DeX / config change dropped in-memory state but
 * the container display server or guest is still running.
 *
 * Never runs during user Stop (would resurrect Stop button / RAM graph / FGS).
 *
 * @return true when a live session is bound to a container id
 */
internal fun MainActivity.rehydrateActiveSessionState(): Boolean {
    if (!isLateInit_containerManager()) return false
    if (isUserSessionStopInProgress()) {
        // Ensure UI stays idle while teardown races with the stats poller.
        if (activeContainerId != null) {
            setActiveContainerId(null)
        }
        return false
    }

    val prefs = getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
    val fromPrefs = prefs.getString("active_container_id", null)
    val fromKeepAlive = try {
        SessionKeepAliveService.activeContainerId
    } catch (_: Exception) {
        null
    }

    val candidate = pickActiveContainerCandidate(
        memoryId = activeContainerId,
        keepAliveId = fromKeepAlive,
        prefsId = fromPrefs
    )

    val evidence = hasLiveSessionEvidence()

    if (candidate != null && shouldBindActiveContainer(evidence, userStopInProgress = false)) {
        if (activeContainerId != candidate) {
            setActiveContainerId(candidate)
            Log.i("MainActivity", "Rehydrated activeContainerId=$candidate (DeX/session recover)")
        }
        // Activity recreate loses isX11Started while :x11 + guest may still be up.
        try {
            if (!guiSessionManager.isX11Started &&
                (isDisplayServerRunning() ||
                    (isLateInit_lorieView() && LorieView.connected()) ||
                    guiSessionManager.isX11SessionAlive())
            ) {
                guiSessionManager.markSessionLive()
            }
        } catch (_: Exception) {
        }
        return true
    }

    // No process evidence — clear stale prefs so cards do not stick on Resume.
    if (!evidence) {
        if (fromPrefs != null) {
            prefs.edit().remove("active_container_id").apply()
        }
        if (activeContainerId != null && !isDisplayServerRunning() && !isGuestRuntimeRunning()) {
            // Keep memory id while terminal tabs still exist (resumable shell).
            try {
                if (!guiSessionManager.isX11Started &&
                    !guiSessionManager.isX11SessionAlive() &&
                    terminalSessions.none { it.isRunning } &&
                    terminalSessions.isEmpty()
                ) {
                    setActiveContainerId(null)
                }
            } catch (_: Exception) {
                if (terminalSessions.isEmpty()) {
                    setActiveContainerId(null)
                }
            }
        }
    }
    return false
}
