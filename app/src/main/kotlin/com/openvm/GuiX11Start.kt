package com.openvm

import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.View
import com.openvm.x11.LorieView
import com.openvm.x11.Prefs
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets

/** Native X11 window start and tryX11Connect. */

fun GuiSessionManager.startNativeX11Window() {
    // Session still running after DeX disconnect / activity recreate — reattach UI only.
    val displayStillUp = try {
        isProcessRunningCall(":x11")
    } catch (_: Exception) {
        false
    }
    val alreadyConnected = try {
        LorieView.connected()
    } catch (_: Exception) {
        false
    }
    if (isX11Started || displayStillUp || alreadyConnected) {
        onLog(
            if (isX11Started) {
                "X11 window already active — showing desktop"
            } else {
                "X11 still running after display change — reattaching"
            }
        )
        markSessionLive()
        // Show desktop immediately — do not re-run cold start / kill the live session.
        viewDelegate.setGuiLayoutVisible(true)
        setFullscreen()
        tryX11Connect()
        activity.runOnUiThread {
            try {
                val lorieView = viewDelegate.getLorieView()
                lorieView.visibility = View.VISIBLE
                lorieView.requestFocus()
                lorieView.triggerCallback()
            } catch (_: Exception) {
            }
            // setGuiLayoutVisible shows the boot overlay; dismiss for reattach.
            viewDelegate.hideLoadingOverlay()
            viewDelegate.onSessionStarted()
        }
        return
    }
    clearUserStopForNewSession()
    isX11Started = true
    x11AutoRestartAttempted = false
    x11DisconnectHandled = false
    isRecovering = false
    waitingForDesktop = true
    resetBootingPhase()
    // Version tag so logs prove which APK recovery/PA/FF profile is active
    onLog("GUI engine: recovery-v5 · launch_script_v44 · intentional-logout · host-pulse · firefox_proot_v7 · mini_session_v9 · alpine-tawcroot · kgsl-overlay")

    viewDelegate.setGuiLayoutVisible(true)

    // Enter immersive fullscreen mode
    setFullscreen()
    loadingHandler.postDelayed(fullscreenRunnable, 500)

    applyBootingStatus()
    viewDelegate.getLorieView().visibility = View.GONE

    // 2. Perform heavy setup in a background thread
    Thread {
        try {
            val rootFsDir = getActiveRootFsDir()
            prepareGuiRootfs(rootFsDir)
            // Arch often ships without host-readable XKB → Lorie never binds X0.
            // Install xkeyboard-config via proot before starting the server.
            ensureArchX11HostDeps(rootFsDir)
            stopX11Session()

            // Host PulseAudio (AAudio) — must be up before guest apps connect
            val paOk = HostPulseAudioServer.ensureRunning(activity) { onLog(it) }
            if (!paOk) {
                onLog("! Host PulseAudio failed — guest audio may be silent")
            }

            // Clear stale X11 server log from previous sessions
            File(activity.cacheDir, "x11_server.log").delete()

            val activeContainerId = activeContainerIdProvider()
            val hostTmpDir = createHostTmpDir(activeContainerId)
            hostTmpDirForSession = hostTmpDir
            // Clear any stale desktop-ready marker from a previous session
            File(hostTmpDir, "openvm-desktop-ready").delete()
            val runner = ProotRunner(activity, { onLog(it) }, ProotBinary.Purpose.DESKTOP)

            val resStr = getSessionResolution()
            val engine = ContainerRestoreEngine(activity)
            val sessionUser = bootstrap.resolveUsernameForRootfs(rootFsDir)
            val sessionHome = if (sessionUser == "root") "/root" else "/home/$sessionUser"
            // IMPORTANT: desktop must stay under proot -0 (root caps) so apt/dpkg
            // work inside XFCE (Firefox install, etc.). Identity is presentation
            // only (USER/HOME/XDG + whoami wrappers) — same model as Terminal.
            // proot -i was tried for getuid cosmetics but breaks package installs.
            engine.applySessionIdentity(rootFsDir, sessionUser)
            onLog("Session identity: user=$sessionUser home=$sessionHome (euid stays 0 for apt)")
            val isArchRootfs = com.openvm.gui.isArchRootfs(rootFsDir)
            // Bind GPU when prefs ask for a HW backend (Freedreno/Zink/Auto), not only
            // the legacy hw_accel flag — otherwise Freedreno env has no /dev/kgsl-3d0.
            // Arch+X11: Auto stays unbound (OOM guard). Explicit Freedreno/Zink/Panfrost
            // bind GPU so glmark2 can match the selected driver.
            val configuredGpu = bootstrap.getConfiguredGpuDriverMode(rootFsDir)
            val resolvedGpu = bootstrap.resolveGpuDriverModeForRootfs(rootFsDir, configuredGpu)
            val explicitHwMode = com.openvm.bootstrap.isHardwareGpuDriverMode(configuredGpu)
            val wantHwGpu = bootstrap.wantsHardwareGpuDrivers(configuredGpu)
            val bindGpu = wantHwGpu && (!isArchRootfs || explicitHwMode)
            if (isArchRootfs && wantHwGpu && !explicitHwMode) {
                onLog("Arch X11: GPU device bind disabled for Auto (OOM guard; software GL)")
            } else if (isArchRootfs && explicitHwMode) {
                onLog("Arch X11: GPU bind enabled for explicit driver mode $configuredGpu")
            }
            onLog("GPU mode: configured=$configuredGpu resolved=$resolvedGpu bindGpu=$bindGpu")
            // Force guest env rewrite + lfdevs kgsl overlay every desktop start.
            // Stock Debian only has libdril stubs — must download real Android kgsl.
            // Overlay progress is shown in the GUI log (can take 1–3 min on first run).
            var hasRealKgsl = false
            try {
                if (explicitHwMode &&
                    (resolvedGpu == "adreno_freedreno" || resolvedGpu == "adreno_zink")
                ) {
                    activity.runOnUiThread {
                        viewDelegate.showLoadingStatus("GPU: downloading Mesa drivers…")
                    }
                }
                bootstrap.setupGpuEnvConfig(rootFsDir, configuredGpu, onGpuLog = { onLog(it) })
                hasRealKgsl = com.openvm.bootstrap.rootfsHasKgslDri(rootFsDir)
                onLog(
                    if (hasRealKgsl) {
                        "GPU: real kgsl_dri.so present (native Freedreno path)"
                    } else {
                        "! GPU: real kgsl still MISSING after overlay attempt — software GL this session"
                    }
                )
            } catch (e: Exception) {
                onLog("! setupGpuEnvConfig: ${e.message}")
            }
            val runtimeHint = try {
                if (ProotBinary.resolve(activity, ProotBinary.Purpose.DESKTOP).useTawcroot) {
                    "tawcroot"
                } else {
                    "proot"
                }
            } catch (_: Exception) {
                "proot"
            }
            // Host proot binary advertised to the guest sudo re-exec wrapper.
            // tawcroot sessions point at the classic libproot.so because the
            // wrapper speaks the classic proot CLI.
            val guestProotBinPath = if (runtimeHint == "tawcroot") {
                ProotBinary.classic(activity).launcherPath
            } else {
                try {
                    ProotBinary.resolve(activity, ProotBinary.Purpose.DESKTOP).launcherPath
                } catch (_: Exception) {
                    ProotBinary.classic(activity).launcherPath
                }
            }
            // Alpine + tawcroot: copy host static apk into rootfs (no file binds).
            if (runtimeHint == "tawcroot" && TawcrootAlpineSupport.isAlpineRootfs(rootFsDir)) {
                val staged = TawcrootAlpineSupport.stageApkStatic(activity, rootFsDir)
                if (staged != null) {
                    onLog("Alpine tawcroot: staged apk.static for guest package ops")
                }
            }
            // Inject GPU into proot env -i. If Freedreno was requested but real kgsl is
            // still missing, force software env so we never ship MESA_LOADER=kgsl+stub→zink.
            val effectiveGpu = when {
                resolvedGpu == "adreno_freedreno" && !hasRealKgsl -> "llvmpipe"
                else -> resolvedGpu
            }
            if (effectiveGpu != resolvedGpu) {
                onLog("GPU: env forced $resolvedGpu → $effectiveGpu (no real kgsl module)")
            }
            val gpuEnvPairs = com.openvm.bootstrap.gpuGuestEnvPairs(effectiveGpu)
            val extraEnv = buildMap {
                put("OPENVM_RES", resStr)
                put("OPENVM_SCALE", (selectedScalePct / 100f).toString())
                put("OPENVM_HARDWARE_ACCEL", bindGpu.toString())
                put("USER", sessionUser)
                put("LOGNAME", sessionUser)
                put("HOME", sessionHome)
                put("PWD", sessionHome)
                put("OPENVM_USERNAME", sessionUser)
                put("XDG_CONFIG_HOME", "$sessionHome/.config")
                put("XDG_DATA_HOME", "$sessionHome/.local/share")
                put("XDG_CACHE_HOME", "$sessionHome/.cache")
                put("XDG_RUNTIME_DIR", "/tmp/runtime-$sessionUser")
                // Ensure DISPLAY is present even if launch script is a stub / old
                put("DISPLAY", ":0")
                put("XDG_SESSION_TYPE", "x11")
                // Host PulseAudio (AAudio) — same port as Wayland
                put("PULSE_SERVER", "tcp:127.0.0.1:${HostPulseAudioServer.TCP_PORT}")
                // Reduce glycin usage; bwrap shim covers absolute glycin-svg paths
                put("GLYCIN_DISABLE", "1")
                put("GSK_RENDERER", "cairo")
                put(
                    "OPENVM_MINI_SESSION",
                    if (isArchRootfs || runtimeHint == "tawcroot") "1" else "0"
                )
                put("OPENVM_RUNTIME", runtimeHint)
                // Host paths for the guest sudo re-exec wrapper (restricted-user
                // identity mode). GUI itself stays fake-root — see changeId below.
                put(ProotRunner.ENV_PROOT_ROOTFS, rootFsDir.absolutePath)
                put(ProotRunner.ENV_PROOT_BIN, guestProotBinPath)
                put(ProotRunner.ENV_HOST_TMP, hostTmpDir.absolutePath)
                putAll(gpuEnvPairs)
            }

            onLog("Starting embedded X11 server at $resStr...")
            launchX11Service(hostTmpDir, rootFsDir, resStr)
            // PRoot guests require the filesystem socket TMPDIR/.X11-unix/X0
            // (abstract @/tmp/.X11-unix/X0 is invisible inside proot).
            var x11Ready = waitForX11Ready(hostTmpDir, timeoutMs = 10_000L)
            if (!x11Ready) {
                // Do not re-init X in-process (FORCE_RESTART) — that path SIGSEGVs in
                // libXlorie dixAllocatePrivates / dixRegisterPrivateKey on many devices.
                onLog("X0 missing — cold-restarting :x11 process…")
                coldRestartX11Service(hostTmpDir, rootFsDir, resStr)
                x11Ready = waitForX11Ready(hostTmpDir, timeoutMs = 12_000L)
            }
            if (!x11Ready) {
                onLog("! X11 filesystem socket never appeared — not starting desktop")
                onLog("  Arch fix (Terminal): pacman -S --needed xkeyboard-config")
                onLog("  then: ls -la /usr/share/X11/xkb /usr/share/xkeyboard-config-2")
                onLog("  if X11/xkb is absolute: ln -sfn ../xkeyboard-config-2 /usr/share/X11/xkb")
                onLog("  Force-stop the app and relaunch GUI. Check logcat for LorieNative.")
                waitingForDesktop = false
                isX11Started = false
                activity.runOnUiThread {
                    viewDelegate.showLoadingStatus("X11 failed — fix XKB (see log)")
                }
                return@Thread
            }

            onLog("Starting desktop as $sessionUser (HOME=$sessionHome; root caps for apt/dpkg)…")
            x11SessionProcess = runner.launchPersistent(
                rootFsDir.absolutePath,
                "/usr/local/bin/openvm-launch",
                hostTmpDir.absolutePath,
                extraEnv,
                bindGpuDevices = bindGpu,
                workingDir = sessionHome,
                // GUI stays proot -0 in EVERY identity mode (sudo/root/user):
                // DE first-boot fixups (apt/dpkg state, fontconfig caches, XDG
                // dirs) and in-desktop package installs need a root-backed uid;
                // proot -i was tried for getuid cosmetics and broke installs.
                // Restricted-user identity applies to Terminal sessions only.
                changeId = null
            )

            if (x11SessionProcess == null) {
                onLog("! Failed to start X11 desktop session")
            } else {
                activeContainerId?.let { updateSessionNotificationCall(it, 0) }
                // Monitor the guest process for unexpected death
                startX11SessionDeathMonitor()
            }

            // Start polling for connection
            tryX11Connect()
            viewDelegate.onSessionStarted()

            // Poll X11 server logs. Daemon tailer — stopped and replaced on the
            // next cold start, self-terminates when the session closes.
            stopX11ServerLogTailer()
            val tailer = Thread({ tailX11ServerLog() }, "X11LogTailer")
            tailer.isDaemon = true
            x11ServerLogTailer = tailer
            tailer.start()

            // Start heartbeat monitor to detect dead sessions
            startX11HeartbeatMonitor()
            // Panel Log Out writes /tmp/openvm-session-ended (all distros)
            startLogoutMarkerPoller()

            viewDelegate.startStatsPoller()
        } catch (e: Exception) {
            Log.e("GuiSessionManager", "Error in Native X11 startup", e)
            onLog("! Error in Native X11 startup: ${e.message}")
        }
    }.start()
}

fun GuiSessionManager.tryX11Connect() {
    if (LorieView.connected()) {
        activity.runOnUiThread {
            val lorieView = viewDelegate.getLorieView()
            lorieView.visibility = View.VISIBLE
            lorieView.requestFocus()
            lorieView.requestFocusFromTouch()
            // Keep fancy loading overlay until XFCE/panel is actually painted
            lorieView.reloadPreferences(Prefs(activity))
            lorieView.triggerCallback()
            viewDelegate.startX11AudioBridge()
            viewDelegate.onSessionStarted()
            startDesktopReadyPoller()
        }
        return
    }

    if (x11Service == null) {
        LorieView.requestConnection()
        Handler(Looper.getMainLooper()).postDelayed({ tryX11Connect() }, 500)
        return
    }

    try {
        val pfd: ParcelFileDescriptor? = x11Service?.getXConnection()
        if (pfd != null) {
            onLog("[X11] Establishing connection...")
            LorieView.connect(pfd.detachFd())
            activity.runOnUiThread {
                val lorieView = viewDelegate.getLorieView()
                lorieView.reloadPreferences(Prefs(activity))
                lorieView.triggerCallback()
                lorieView.visibility = View.VISIBLE
                lorieView.requestFocus()
                lorieView.requestFocusFromTouch()
                // Do NOT hide loading yet — wait for xfce4-panel (desktop ready marker)
                viewDelegate.startX11AudioBridge()
                viewDelegate.onSessionStarted()
                startDesktopReadyPoller()
            }
        } else {
            Handler(Looper.getMainLooper()).postDelayed({ tryX11Connect() }, 500)
        }
    } catch (e: Exception) {
        onLog("! X11 connect error: ${e.message}")
        x11Service = null
        Handler(Looper.getMainLooper()).postDelayed({ tryX11Connect() }, 1000)
    }
}

/**
 * X11 server log tailer (at most one at a time). Daemon so it can never keep
 * the JVM alive at app exit; interrupted and replaced whenever a new cold
 * desktop session starts; self-terminates when the session lifecycle flag
 * [GuiSessionManager.isX11Started] flips false (user stop / teardown), which
 * replaces the old `isGuiVisible()` condition that never fired on session
 * close and permanently killed tailing after any tab switch.
 */
@Volatile
private var x11ServerLogTailer: Thread? = null

private fun stopX11ServerLogTailer() {
    try {
        x11ServerLogTailer?.interrupt()
    } catch (_: Throwable) {
    }
    x11ServerLogTailer = null
}

/**
 * Canonical skip loop: InputStream.skip may skip fewer bytes than requested,
 * so keep skipping (byte-by-byte fallback per the JDK contract) until [count]
 * is consumed. Returns false on EOF before the target — file was rotated or
 * truncated and the caller should restart from the head.
 */
private fun skipFully(input: InputStream, count: Long): Boolean {
    var remaining = count
    while (remaining > 0) {
        val skipped = input.skip(remaining)
        when {
            skipped > 0 -> remaining -= skipped
            input.read() == -1 -> return false
            else -> remaining -= 1
        }
    }
    return true
}

private fun GuiSessionManager.tailX11ServerLog() {
    val logFile = File(activity.cacheDir, "x11_server.log")
    var lastPos = 0L
    var consecutiveErrors = 0
    try {
        while (isX11Started) {
            if (logFile.isFile) {
                try {
                    // Rotated/truncated file: saved position is past EOF → re-read head.
                    if (logFile.length() < lastPos) lastPos = 0L
                    logFile.inputStream().use { input ->
                        if (skipFully(input, lastPos)) {
                            val chunk = input.readBytes()
                            if (chunk.isNotEmpty()) {
                                lastPos += chunk.size
                                emitX11LogChunk(chunk)
                            }
                        } else {
                            lastPos = 0L
                        }
                    }
                    consecutiveErrors = 0
                } catch (e: Exception) {
                    // Transient glitch: keep going. Repeated failure (e.g. dead
                    // delegate after activity destroy) → stop instead of a zombie loop.
                    if (++consecutiveErrors >= 3) {
                        Log.w("GuiSessionManager", "X11 log tailer giving up: ${e.message}")
                        return
                    }
                }
            }
            try {
                Thread.sleep(1000)
            } catch (_: InterruptedException) {
                break
            }
        }
    } catch (t: Throwable) {
        Log.e("GuiSessionManager", "X11 log tailer stopped", t)
    }
}

private fun GuiSessionManager.emitX11LogChunk(chunk: ByteArray) {
    val lines = chunk.toString(StandardCharsets.UTF_8).split('\n')
    for ((index, line) in lines.withIndex()) {
        // A trailing \n produces one empty trailing element — not a real line.
        if (index == lines.size - 1 && line.isEmpty()) break
        onLog("[X11-SVR] ${line.removeSuffix("\r")}")
    }
}

/**
 * Keep the loading overlay until the guest writes /tmp/openvm-desktop-ready
 * (bound to [hostTmpDirForSession]), which happens once xfce4-panel / mate-panel /
 * lxqt-panel is running — or after a timeout so users are never stuck forever.
 */
