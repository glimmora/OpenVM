package com.openvm

import android.content.Context
import android.net.Uri
import android.util.Log
import com.openvm.util.TarHardlinkSafeExtract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local self-diagnostics + one-tap repair. Everything here runs on-device with
 * NO network access — except [repair] step 4, which reuses the existing
 * [repairArtixGlibcIfNeeded] (pacman upgrade, network by design) and only for
 * Artix rootfs missing the repair stamp.
 *
 * Checks never mutate the guest; repair only calls utilities that already exist
 * elsewhere in the repo (never re-implemented here):
 *  - [GuiSessionManager.repairBinSh]
 *  - [ContainerRestoreEngine.repairDpkgState]
 *  - [Bootstrap.setupDNS] (resolv.conf / hosts rewrite)
 *  - [repairArtixGlibcIfNeeded] ([ArtixGlibcRepair])
 *  - [ContainerRestoreEngine.syncContainerUsername]
 */
object DiagnosticsCenter {

    private const val TAG = "DiagnosticsCenter"

    enum class Status { OK, WARN, FAIL }

    data class CheckResult(
        val name: String,
        val status: Status,
        val detail: String
    )

    // ── Runtime checks ───────────────────────────────────────────────────────

    /**
     * Run all local self-checks. Heavy parts (rootfs size walk) are I/O bound,
     * so callers should run this off the main thread — [DiagnosticsScreen] uses
     * Dispatchers.IO.
     */
    fun runtimeChecks(context: Context, containerId: String?): List<CheckResult> {
        val results = mutableListOf<CheckResult>()
        try {
            results += nativeEngineChecks(context)
        } catch (t: Throwable) {
            Log.e(TAG, "nativeEngineChecks failed", t)
            results += CheckResult("Engine libraries", Status.FAIL, "Check failed: ${t.message}")
        }
        if (containerId != null) {
            try {
                results += guestChecks(context, containerId)
            } catch (t: Throwable) {
                Log.e(TAG, "guestChecks failed", t)
                results += CheckResult("Guest rootfs", Status.FAIL, "Check failed: ${t.message}")
            }
            try {
                results += diskSpaceCheck(context, containerId)
            } catch (t: Throwable) {
                Log.e(TAG, "diskSpaceCheck failed", t)
                results += CheckResult("Disk space", Status.FAIL, "Check failed: ${t.message}")
            }
        }
        try {
            results += installLogCheck(containerId)
        } catch (t: Throwable) {
            Log.e(TAG, "installLogCheck failed", t)
            results += CheckResult("Install log", Status.WARN, "Check failed: ${t.message}")
        }
        try {
            results += x11LogCheck(context)
        } catch (t: Throwable) {
            Log.e(TAG, "x11LogCheck failed", t)
            results += CheckResult("X11 server log", Status.WARN, "Check failed: ${t.message}")
        }
        return results
    }

    /** (a) Engine binaries in nativeLibraryDir + bundled asset shims. */
    private fun nativeEngineChecks(context: Context): List<CheckResult> {
        val out = mutableListOf<CheckResult>()
        val nativeDir = File(
            context.applicationInfo.nativeLibraryDir ?: context.filesDir.absolutePath
        )

        // Mandatory engines — a missing/immutable one means the APK build is broken.
        for (lib in listOf("libproot.so", "libprootloader.so", "libtoybox.so")) {
            val f = File(nativeDir, lib)
            out += when {
                !f.exists() -> CheckResult(
                    "Engine library $lib",
                    Status.FAIL,
                    "Missing from ${nativeDir.absolutePath}. The APK build is broken " +
                        "(prebuilt engine not packaged) — reinstall the app."
                )
                !f.canExecute() -> CheckResult(
                    "Engine library $lib",
                    Status.FAIL,
                    "Present at ${f.absolutePath} but not executable. The APK build is " +
                        "broken — reinstall the app."
                )
                else -> CheckResult(
                    "Engine library $lib",
                    Status.OK,
                    "Found and executable (${f.length()} bytes)."
                )
            }
        }

        // Optional tawcroot engine.
        val tawcroot = File(nativeDir, "libtawcroot.so")
        out += if (tawcroot.exists()) {
            CheckResult(
                "Engine library libtawcroot.so",
                Status.OK,
                "Tawcroot systrap engine available (${tawcroot.length()} bytes)."
            )
        } else {
            CheckResult(
                "Engine library libtawcroot.so",
                Status.WARN,
                "Not packaged — sessions fall back to the classic proot engine."
            )
        }

        // Classic engine self-test (ProotBinary preflight): can libproot.so
        // actually exec on this device? A dangling DT_NEEDED (the
        // libtalloc.so.2 gap shipped in v1.6.0) kills every classic session
        // with CANNOT LINK EXECUTABLE before any guest output appears.
        val preflight = ProotBinary.classicPreflightResult
        out += when (preflight) {
            null -> CheckResult(
                "Classic engine self-test",
                Status.WARN,
                "Not run yet in this session — it executes with the first session start."
            )
            true -> CheckResult(
                "Classic engine self-test",
                Status.OK,
                "libproot.so --version ran successfully — the classic engine links and execs."
            )
            else -> CheckResult(
                "Classic engine self-test",
                Status.FAIL,
                "libproot.so failed to exec (CANNOT LINK EXECUTABLE — dangling DT_NEEDED " +
                    "or ABI mismatch). Sessions fall back to tawcroot when packaged; " +
                    "otherwise reinstall the app."
            )
        }

        // Mandatory asset shims (package-manager hardlink/uid shims + xbps helper).
        for (asset in listOf("link_shim.so", "openvm_uid_spoof.so", "openvm_xbps_materialize.py")) {
            out += if (assetExists(context, asset)) {
                CheckResult(
                    "Asset shim $asset",
                    Status.OK,
                    "Bundled in the APK assets."
                )
            } else {
                CheckResult(
                    "Asset shim $asset",
                    Status.FAIL,
                    "Missing from APK assets — the shim cannot be deployed into the guest. " +
                        "The APK build is broken — reinstall the app."
                )
            }
        }

        // Optional audio (host PulseAudio daemon, shipped under assets/pulse/
        // and runtime-extracted — see HostPulseAudioServer) + GPU (libhybris).
        val pulseBundled = assetExists(context, "pulse/libpulseaudio_exec.so")
        out += if (pulseBundled) {
            CheckResult(
                "Audio: host PulseAudio",
                Status.OK,
                "PulseAudio stack bundled in assets/pulse/ — desktop audio bridge available."
            )
        } else {
            CheckResult(
                "Audio: host PulseAudio",
                Status.WARN,
                "PulseAudio stack not packaged — desktop audio will be unavailable."
            )
        }

        val hybris = try {
            assetExists(context, LibhybrisRuntime.ASSET_TAR)
        } catch (t: Throwable) {
            Log.w(TAG, "hybris asset check: ${t.message}")
            false
        }
        out += if (hybris) {
            CheckResult(
                "GPU: libhybris pack",
                Status.OK,
                "Hardware GLES overlay available for supported devices."
            )
        } else {
            CheckResult(
                "GPU: libhybris pack",
                Status.WARN,
                "libhybris asset not bundled — GPU stays on software rendering (llvmpipe)."
            )
        }

        return out
    }

    /** (b) Guest rootfs, distro identity and DNS configuration. */
    private fun guestChecks(context: Context, containerId: String): List<CheckResult> {
        val out = mutableListOf<CheckResult>()
        val rootfs = File(ContainerManager(context).getContainerRootfsPath(containerId))

        val hasShell = try {
            TarHardlinkSafeExtract.hasGuestShell(rootfs)
        } catch (t: Throwable) {
            Log.w(TAG, "hasGuestShell: ${t.message}")
            false
        }
        out += when {
            !rootfs.isDirectory -> CheckResult(
                "Guest rootfs",
                Status.FAIL,
                "No rootfs directory at ${rootfs.absolutePath} — the container is not installed."
            )
            hasShell -> CheckResult(
                "Guest rootfs",
                Status.OK,
                "Rootfs present and /bin/sh resolves (${rootfs.absolutePath})."
            )
            else -> CheckResult(
                "Guest rootfs",
                Status.FAIL,
                "Rootfs exists but /bin/sh is missing — extraction is incomplete. " +
                    "Delete and reinstall the container."
            )
        }

        val osRelease = File(rootfs, "etc/os-release")
        if (osRelease.isFile) {
            val content = try {
                osRelease.readText()
            } catch (t: Throwable) {
                Log.w(TAG, "os-release read: ${t.message}")
                ""
            }
            val prettyName = content.lineSequence()
                .firstOrNull { it.trim().startsWith("PRETTY_NAME=") }
                ?.substringAfter('=')
                ?.trim()
                ?.trim('"')
                ?.trim('\'')
            val distroId = content.lineSequence()
                .firstOrNull { it.trim().startsWith("ID=") }
                ?.substringAfter('=')
                ?.trim()
            val label = prettyName ?: distroId
            out += if (label.isNullOrBlank()) {
                CheckResult(
                    "Guest /etc/os-release",
                    Status.WARN,
                    "Present but no PRETTY_NAME/ID — distro detection will use defaults."
                )
            } else {
                CheckResult("Guest /etc/os-release", Status.OK, "Distro: $label")
            }
        } else {
            out += CheckResult(
                "Guest /etc/os-release",
                Status.WARN,
                "etc/os-release missing — distro detection falls back to defaults."
            )
        }

        val resolv = File(rootfs, "etc/resolv.conf")
        out += when {
            !resolv.isFile -> CheckResult(
                "Guest DNS (resolv.conf)",
                Status.WARN,
                "etc/resolv.conf missing — the guest has no DNS. Run repair to write " +
                    "nameservers 8.8.8.8 / 1.1.1.1."
            )
            else -> {
                val content = try {
                    resolv.readText()
                } catch (t: Throwable) {
                    Log.w(TAG, "resolv.conf read: ${t.message}")
                    ""
                }
                val servers = content.lineSequence()
                    .filter { it.trim().startsWith("nameserver") }
                    .map { it.trim().removePrefix("nameserver").trim() }
                    .toList()
                when {
                    content.contains("127.0.0.53") -> CheckResult(
                        "Guest DNS (resolv.conf)",
                        Status.WARN,
                        "resolv.conf points at the systemd-resolved stub 127.0.0.53, " +
                            "which fails under PRoot. Run repair to rewrite it."
                    )
                    servers.isEmpty() -> CheckResult(
                        "Guest DNS (resolv.conf)",
                        Status.WARN,
                        "resolv.conf has no nameserver entry — DNS will fail. " +
                            "Run repair to rewrite it."
                    )
                    else -> CheckResult(
                        "Guest DNS (resolv.conf)",
                        Status.OK,
                        "nameserver ${servers.joinToString(", ") { it }}"
                    )
                }
            }
        }

        return out
    }

    /** (c) Usable space vs 2x the rootfs size (room for package operations). */
    private fun diskSpaceCheck(context: Context, containerId: String): List<CheckResult> {
        val rootfs = File(ContainerManager(context).getContainerRootfsPath(containerId))
        if (!rootfs.isDirectory) return emptyList()

        val usable = try {
            rootfs.usableSpace
        } catch (t: Throwable) {
            Log.w(TAG, "usableSpace: ${t.message}")
            -1L
        }
        val rootfsBytes = try {
            var total = 0L
            rootfs.walkBottomUp().forEach { f ->
                if (f.isFile) total += f.length()
            }
            total
        } catch (t: Throwable) {
            Log.w(TAG, "rootfs size walk incomplete: ${t.message}")
            -1L
        }
        if (usable < 0 || rootfsBytes < 0) {
            return listOf(
                CheckResult(
                    "Disk space",
                    Status.WARN,
                    "Could not measure free space / rootfs size reliably."
                )
            )
        }
        val mb = { v: Long -> "%.1f MB".format(v / (1024.0 * 1024.0)) }
        return when {
            usable < rootfsBytes -> listOf(
                CheckResult(
                    "Disk space",
                    Status.FAIL,
                    "Only ${mb(usable)} usable — less than the rootfs itself (${mb(rootfsBytes)}). " +
                        "Free space before doing anything else."
                )
            )
            usable < 2 * rootfsBytes -> listOf(
                CheckResult(
                    "Disk space",
                    Status.WARN,
                    "${mb(usable)} usable vs ${mb(rootfsBytes)} rootfs — below the 2x " +
                        "recommendation. Package installs may run out of space."
                )
            )
            else -> listOf(
                CheckResult(
                    "Disk space",
                    Status.OK,
                    "${mb(usable)} usable for a ${mb(rootfsBytes)} rootfs (≥ 2x headroom)."
                )
            )
        }
    }

    /** (d) Tail of the last persisted install log. */
    private fun installLogCheck(containerId: String?): List<CheckResult> {
        val tail = SetupLogPersistor.tail(containerId, 8)
        return if (tail.isEmpty()) {
            listOf(
                CheckResult(
                    "Install log",
                    Status.WARN,
                    "No persisted install log for this container yet " +
                        "(see the Logs section for the general bucket)."
                )
            )
        } else {
            listOf(
                CheckResult(
                    "Install log (last ${tail.size} lines)",
                    Status.OK,
                    tail.joinToString("\n")
                )
            )
        }
    }

    /** (e) x11_server.log tail — only reported when the file exists. */
    private fun x11LogCheck(context: Context): List<CheckResult> {
        val logFile = File(context.cacheDir, "x11_server.log")
        if (!logFile.isFile) return emptyList()
        val lines = try {
            logFile.readLines()
        } catch (t: Throwable) {
            Log.w(TAG, "x11_server.log read: ${t.message}")
            return emptyList()
        }
        val tail = lines.takeLast(2)
        val looksFatal = tail.any {
            it.contains("FatalError", ignoreCase = true) ||
                it.contains("Segmentation fault", ignoreCase = true) ||
                it.contains("(EE)", ignoreCase = true)
        }
        return listOf(
            CheckResult(
                "X11 server log (last 2 lines)",
                if (looksFatal) Status.WARN else Status.OK,
                tail.joinToString("\n").ifBlank { "(empty log)" }
            )
        )
    }

    private fun assetExists(context: Context, name: String): Boolean {
        return try {
            // AssetManager.open() throws FileNotFoundException when the entry is
            // absent — same lookup the deploy code relies on.
            context.assets.open(name).use { it.available() }
            true
        } catch (t: Throwable) {
            Log.d(TAG, "assetExists($name): ${t.message}")
            false
        }
    }

    // ── Repair ────────────────────────────────────────────────────────────────

    /**
     * Run the existing repair utilities against [containerId], logging every
     * step into the persisted log. Requires the MainActivity context for the
     * two GuiSessionManager-based steps; other steps work with any context.
     */
    suspend fun repair(context: Context, containerId: String?): Result<Unit> =
        withContext(Dispatchers.IO) {
            SetupLogPersistor.ensure(context)
            val log: (String) -> Unit = { msg ->
                Log.i(TAG, msg)
                SetupLogPersistor.append(containerId, msg)
            }
            log("== Diagnostics repair started ==")
            try {
                if (containerId == null) {
                    log("No container selected — guest-level repair steps need a container.")
                    log("== Repair finished (nothing to do) ==")
                    return@withContext Result.success(Unit)
                }
                val rootfs = File(ContainerManager(context).getContainerRootfsPath(containerId))
                if (!rootfs.isDirectory) {
                    throw IllegalStateException(
                        "Container rootfs missing at ${rootfs.absolutePath}"
                    )
                }

                // 1) /bin/sh symlink repair (GuiSessionManager.repairBinSh).
                val manager = (context as? MainActivity)?.guiSessionManager
                if (manager != null) {
                    log("Step 1/5: repairing /bin/sh symlink…")
                    try {
                        manager.repairBinSh(rootfs)
                        log("Step 1/5: /bin/sh repair done")
                    } catch (t: Throwable) {
                        log("! Step 1/5 /bin/sh repair failed: ${t.message}")
                    }
                } else {
                    log("Step 1/5 skipped: /bin/sh repair needs the main activity.")
                }

                // 2) dpkg locks / status / var-run layout.
                log("Step 2/5: cleaning dpkg state…")
                try {
                    ContainerRestoreEngine(context).repairDpkgState(rootfs, onLog = log)
                } catch (t: Throwable) {
                    log("! Step 2/5 dpkg repair failed: ${t.message}")
                }

                // 3) resolv.conf / hosts rewrite (Bootstrap.setupDNS).
                log("Step 3/5: rewriting resolv.conf + hosts…")
                try {
                    val bootstrap = (context as? MainActivity)?.bootstrap ?: Bootstrap(context)
                    bootstrap.setupDNS(rootfs)
                    log("Step 3/5: DNS set (nameserver 8.8.8.8, 1.1.1.1)")
                } catch (t: Throwable) {
                    log("! Step 3/5 DNS rewrite failed: ${t.message}")
                }

                // 4) Artix glibc refresh — only fires for Artix rootfs missing
                //    the stamp; pacman needs network by design.
                if (manager != null) {
                    log("Step 4/5: Artix glibc repair (only when needed)…")
                    try {
                        manager.repairArtixGlibcIfNeeded(rootfs)
                    } catch (t: Throwable) {
                        log("! Step 4/5 Artix glibc repair failed: ${t.message}")
                    }
                } else {
                    log("Step 4/5 skipped: Artix glibc repair needs the main activity.")
                }

                // 5) Guest username sync (config + identity files).
                log("Step 5/5: syncing guest username…")
                try {
                    val synced = ContainerRestoreEngine(context).syncContainerUsername(
                        rootfs, containerId, ContainerManager(context), onLog = log
                    )
                    log("Step 5/5: guest user '$synced'")
                } catch (t: Throwable) {
                    log("! Step 5/5 username sync failed: ${t.message}")
                }

                log("== Repair finished ==")
                Result.success(Unit)
            } catch (t: Throwable) {
                log("! Repair failed: ${t.message}")
                Log.e(TAG, "repair failed", t)
                Result.failure(t)
            }
        }

    // ── Export ─────────────────────────────────────────────────────────────────

    /**
     * Write a plain-text snapshot (all check results + log tails) to [uri]
     * via ContentResolver (SAF CreateDocument target).
     */
    fun exportSnapshot(context: Context, containerId: String?, uri: Uri): Result<Unit> {
        return try {
            SetupLogPersistor.ensure(context)
            val text = buildSnapshotText(context, containerId)
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: run {
                Log.e(TAG, "exportSnapshot: openOutputStream returned null for $uri")
                return Result.failure(IllegalStateException("Could not open $uri for writing"))
            }
            Log.i(TAG, "exportSnapshot: wrote ${text.length} chars")
            Result.success(Unit)
        } catch (t: Throwable) {
            Log.e(TAG, "exportSnapshot failed", t)
            Result.failure(t)
        }
    }

    /** Human-readable snapshot text: header + checks + setup log tail + X11 tail. */
    internal fun buildSnapshotText(context: Context, containerId: String?): String {
        val sb = StringBuilder()
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        sb.append("OpenVM diagnostics snapshot\n")
        sb.append("Time: ").append(stamp).append('\n')
        sb.append("Container: ").append(containerId ?: "(none)").append('\n')
        try {
            @Suppress("DEPRECATION")
            val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
            sb.append("App version: ").append(version).append('\n')
        } catch (t: Throwable) {
            sb.append("App version: unknown (${t.message})\n")
        }
        sb.append('\n')

        sb.append("== Runtime checks ==\n")
        runtimeChecks(context, containerId).forEach { r ->
            val detail = r.detail.replace("\n", "\n    ")
            sb.append('[').append(r.status).append("] ")
                .append(r.name).append(": ")
                .append(detail).append('\n')
        }
        sb.append('\n')

        sb.append("== Setup log (persisted tail) ==\n")
        val logTail = SetupLogPersistor.tail(containerId, 200)
        if (logTail.isEmpty()) {
            sb.append("(empty)\n")
        } else {
            logTail.forEach { line ->
                sb.append(SetupLogSupport.stripAnsi(line)).append('\n')
            }
        }
        sb.append('\n')

        val x11Log = File(context.cacheDir, "x11_server.log")
        if (x11Log.isFile) {
            sb.append("== x11_server.log (tail) ==\n")
            try {
                x11Log.readLines().takeLast(40).forEach { sb.append(it).append('\n') }
            } catch (t: Throwable) {
                sb.append("(unreadable: ").append(t.message).append(")\n")
            }
        }
        return sb.toString()
    }
}
