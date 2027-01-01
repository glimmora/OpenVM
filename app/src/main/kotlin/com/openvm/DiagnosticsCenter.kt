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

    // ── Pure decision helpers (no Android framework calls; unit-tested) ─────

    /** Core directories every supported rootfs must have (symlinks count). */
    internal val CORE_ROOTFS_DIRS = listOf("bin", "etc", "usr")

    /**
     * Minimum free space kept on the app data partition — headroom for the
     * persisted log, repair steps and package operations.
     */
    internal const val MIN_FREE_BYTES: Long = 256L * 1024 * 1024

    /**
     * Missing mandatory core directories of [rootfs] (empty = healthy).
     * Uses [TarHardlinkSafeExtract.existsInRootfs] so usr-merge layouts
     * (bin → usr/bin) and guest-absolute symlinks count as present.
     */
    internal fun missingCoreDirs(rootfs: File): List<String> =
        CORE_ROOTFS_DIRS.filter { !TarHardlinkSafeExtract.existsInRootfs(File(rootfs, it)) }

    /** resolv.conf classification for the DNS check. */
    internal enum class DnsVerdict { OK, MISSING, SYSTEMD_RESOLVED_STUB, NO_NAMESERVER }

    /** Extract the `nameserver X` entries from resolv.conf content. */
    internal fun parseNameservers(content: String): List<String> =
        content.lineSequence()
            .filter { it.trim().startsWith("nameserver") }
            .map { it.trim().removePrefix("nameserver").trim() }
            .toList()

    /**
     * Classify etc/resolv.conf content ([content] null = file missing):
     * the systemd-resolved stub 127.0.0.53 fails under PRoot, and a file
     * without nameserver entries leaves the guest without DNS.
     */
    internal fun classifyDns(content: String?): DnsVerdict = when {
        content == null -> DnsVerdict.MISSING
        content.contains("127.0.0.53") -> DnsVerdict.SYSTEMD_RESOLVED_STUB
        parseNameservers(content).isEmpty() -> DnsVerdict.NO_NAMESERVER
        else -> DnsVerdict.OK
    }

    /** Free-space verdict; [rootfsBytes] 0 = rootfs size unknown/not applicable. */
    internal enum class DiskVerdict { OK, LOW_HEADROOM, CRITICAL, UNMEASURABLE }

    /**
     * Absolute floor first (friendly threshold on the app data partition),
     * then the relative 2x-rootfs recommendation.
     */
    internal fun diskSpaceVerdict(usableBytes: Long, rootfsBytes: Long): DiskVerdict = when {
        usableBytes < 0 -> DiskVerdict.UNMEASURABLE
        usableBytes < MIN_FREE_BYTES -> DiskVerdict.CRITICAL
        rootfsBytes > 0 && usableBytes < rootfsBytes -> DiskVerdict.CRITICAL
        rootfsBytes > 0 && usableBytes < 2 * rootfsBytes -> DiskVerdict.LOW_HEADROOM
        else -> DiskVerdict.OK
    }

    /**
     * Pure package-database verdict. dpkg needs var/lib/dpkg/status with
     * content (repair step 2 can rebuild it); pacman needs a populated
     * var/lib/pacman/local (no local repair exists — reinstall). Distros using
     * another package manager (apk, xbps, rpm…) are reported as not checked.
     * Every FAIL detail names its fix (repair step or manual instruction).
     */
    internal fun packageDbVerdict(
        dpkgDirExists: Boolean,
        dpkgStatusExists: Boolean,
        dpkgStatusBytes: Long,
        pacmanLocalExists: Boolean,
        pacmanLocalEntries: Int
    ): CheckResult = when {
        dpkgDirExists && !dpkgStatusExists -> CheckResult(
            "Package database",
            Status.FAIL,
            "var/lib/dpkg/status is missing — apt/dpkg will fail. Run repair " +
                "(step 2 rebuilds the dpkg directory and status file)."
        )
        dpkgDirExists && dpkgStatusBytes == 0L -> CheckResult(
            "Package database",
            Status.WARN,
            "var/lib/dpkg/status is empty — no packages recorded. Run repair, " +
                "then reinstall the container if apt still fails."
        )
        dpkgDirExists -> CheckResult(
            "Package database",
            Status.OK,
            "dpkg status present ($dpkgStatusBytes bytes)."
        )
        pacmanLocalExists && pacmanLocalEntries < 0 -> CheckResult(
            "Package database",
            Status.WARN,
            "var/lib/pacman/local exists but could not be inspected."
        )
        pacmanLocalExists && pacmanLocalEntries == 0 -> CheckResult(
            "Package database",
            Status.FAIL,
            "var/lib/pacman/local is empty — pacman cannot see installed packages. " +
                "Repair does not touch the pacman database: reinstall the container."
        )
        pacmanLocalExists -> CheckResult(
            "Package database",
            Status.OK,
            "pacman local database populated ($pacmanLocalEntries entries)."
        )
        else -> CheckResult(
            "Package database",
            Status.WARN,
            "No dpkg/pacman database found — the distro uses another package " +
                "manager (not checked)."
        )
    }

    /**
     * Critical-path permission verdict under PRoot constraints. Android owns
     * the whole rootfs tree (app uid), so ownership checks are meaningless —
     * what matters is that the repair path itself can write the rootfs, etc/
     * (DNS rewrite) and var/ (dpkg/pacman state).
     */
    internal fun permissionsVerdict(
        rootfsWritable: Boolean,
        etcWritable: Boolean,
        varWritable: Boolean
    ): Status =
        if (rootfsWritable && etcWritable && varWritable) Status.OK else Status.FAIL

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
        }
        // (c) runs even without a container: the app data partition hosts the
        // persisted log and every rootfs, so its headroom always matters.
        try {
            results += diskSpaceCheck(context, containerId)
        } catch (t: Throwable) {
            Log.e(TAG, "diskSpaceCheck failed", t)
            results += CheckResult("Disk space", Status.FAIL, "Check failed: ${t.message}")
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

    /** (b) Guest rootfs layout, distro identity, package DB, permissions and DNS. */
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
                "No rootfs directory at ${rootfs.absolutePath} — the container is not " +
                    "installed. Install it again from the home screen."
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
                    "Run repair first (step 1 rebuilds the /bin/sh symlink); if the " +
                    "shell is still missing, delete and reinstall the container."
            )
        }

        // Core directory layout — missing bin/etc/usr means the extraction is
        // incomplete (repair cannot recreate these; reinstall is the fix).
        if (rootfs.isDirectory) {
            val missing = missingCoreDirs(rootfs)
            out += if (missing.isEmpty()) {
                CheckResult(
                    "Guest rootfs layout",
                    Status.OK,
                    "Core directories present: ${CORE_ROOTFS_DIRS.joinToString(", ")}."
                )
            } else {
                CheckResult(
                    "Guest rootfs layout",
                    Status.FAIL,
                    "Missing core directories: ${missing.joinToString(", ")}. Extraction " +
                        "is incomplete — delete and reinstall the container " +
                        "(repair cannot recreate these)."
                )
            }
            if (missing.isEmpty()) {
                out += packageDbCheck(rootfs)
                out += permissionsCheck(rootfs)
            }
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
        val resolvText = if (!resolv.isFile) {
            null
        } else {
            try {
                resolv.readText()
            } catch (t: Throwable) {
                Log.w(TAG, "resolv.conf read: ${t.message}")
                ""
            }
        }
        out += when (classifyDns(resolvText)) {
            DnsVerdict.OK -> CheckResult(
                "Guest DNS (resolv.conf)",
                Status.OK,
                "nameserver ${parseNameservers(resolvText.orEmpty()).joinToString(", ")}"
            )
            DnsVerdict.MISSING -> CheckResult(
                "Guest DNS (resolv.conf)",
                Status.WARN,
                "etc/resolv.conf missing — the guest has no DNS. Run repair to write " +
                    "nameservers 8.8.8.8 / 1.1.1.1."
            )
            DnsVerdict.SYSTEMD_RESOLVED_STUB -> CheckResult(
                "Guest DNS (resolv.conf)",
                Status.WARN,
                "resolv.conf points at the systemd-resolved stub 127.0.0.53, " +
                    "which fails under PRoot. Run repair to rewrite it."
            )
            DnsVerdict.NO_NAMESERVER -> CheckResult(
                "Guest DNS (resolv.conf)",
                Status.WARN,
                "resolv.conf has no nameserver entry — DNS will fail. " +
                    "Run repair to rewrite it."
            )
        }

        return out
    }

    /** dpkg/pacman database health via the pure [packageDbVerdict]. */
    private fun packageDbCheck(rootfs: File): CheckResult {
        val dpkgDir = File(rootfs, "var/lib/dpkg")
        val status = File(dpkgDir, "status")
        val dpkgDirExists = TarHardlinkSafeExtract.existsInRootfs(dpkgDir)
        val dpkgStatusExists = TarHardlinkSafeExtract.existsInRootfs(status)
        val dpkgStatusBytes = try {
            if (status.isFile) status.length() else 0L
        } catch (t: Throwable) {
            Log.w(TAG, "dpkg status length: ${t.message}")
            0L
        }
        val pacmanLocal = File(rootfs, "var/lib/pacman/local")
        val pacmanEntries = try {
            pacmanLocal.list()?.size ?: -1
        } catch (t: Throwable) {
            Log.w(TAG, "pacman local list: ${t.message}")
            -1
        }
        return packageDbVerdict(
            dpkgDirExists = dpkgDirExists,
            dpkgStatusExists = dpkgStatusExists,
            dpkgStatusBytes = dpkgStatusBytes,
            pacmanLocalExists = pacmanLocal.isDirectory,
            pacmanLocalEntries = pacmanEntries
        )
    }

    /** Critical-path writability via the pure [permissionsVerdict]. */
    private fun permissionsCheck(rootfs: File): CheckResult {
        val verdict = permissionsVerdict(
            rootfsWritable = rootfs.canWrite(),
            etcWritable = File(rootfs, "etc").canWrite(),
            varWritable = File(rootfs, "var").canWrite()
        )
        return if (verdict == Status.OK) {
            CheckResult(
                "Rootfs permissions",
                Status.OK,
                "Rootfs, etc/ and var/ are writable by the app — repairs can apply."
            )
        } else {
            CheckResult(
                "Rootfs permissions",
                Status.FAIL,
                "Rootfs, etc/ or var/ is not writable by the app — repairs and " +
                    "package installs will fail. Fix: Android Settings → Apps → " +
                    "OpenVM → Storage → Clear storage (removes all containers), " +
                    "then reinstall the app."
            )
        }
    }

    /**
     * (c) Usable space on the app data partition: an absolute minimum first
     * (friendly threshold), then 2x the rootfs size for package operations.
     */
    private fun diskSpaceCheck(context: Context, containerId: String?): List<CheckResult> {
        val name = if (containerId != null) "Disk space" else "Disk space (app data)"
        // Every rootfs lives under filesDir, so filesDir.usableSpace measures
        // the same partition even when the container's rootfs is missing.
        val usable = try {
            context.filesDir.usableSpace
        } catch (t: Throwable) {
            Log.w(TAG, "usableSpace: ${t.message}")
            -1L
        }
        val rootfsBytes = if (containerId == null) {
            0L
        } else {
            val rootfs = File(ContainerManager(context).getContainerRootfsPath(containerId))
            if (!rootfs.isDirectory) {
                0L
            } else {
                try {
                    var total = 0L
                    rootfs.walkBottomUp().forEach { f ->
                        if (f.isFile) total += f.length()
                    }
                    total
                } catch (t: Throwable) {
                    Log.w(TAG, "rootfs size walk incomplete: ${t.message}")
                    0L
                }
            }
        }
        val mb = { v: Long -> "%.1f MB".format(v / (1024.0 * 1024.0)) }
        val result = when (diskSpaceVerdict(usable, rootfsBytes)) {
            DiskVerdict.UNMEASURABLE -> CheckResult(
                name,
                Status.WARN,
                "Could not measure free space reliably."
            )
            DiskVerdict.CRITICAL -> CheckResult(
                name,
                Status.FAIL,
                if (rootfsBytes > 0 && usable < rootfsBytes) {
                    "Only ${mb(usable)} usable — less than the rootfs itself " +
                        "(${mb(rootfsBytes)}). Free space before doing anything else " +
                        "(delete unused containers or files)."
                } else {
                    "Only ${mb(usable)} usable on the app data partition — below the " +
                        "${mb(MIN_FREE_BYTES)} minimum. Free space before doing anything " +
                        "else (delete unused containers or files)."
                }
            )
            DiskVerdict.LOW_HEADROOM -> CheckResult(
                name,
                Status.WARN,
                "${mb(usable)} usable vs ${mb(rootfsBytes)} rootfs — below the 2x " +
                    "recommendation. Package installs may run out of space."
            )
            DiskVerdict.OK -> CheckResult(
                name,
                Status.OK,
                if (rootfsBytes > 0) {
                    "${mb(usable)} usable for a ${mb(rootfsBytes)} rootfs (≥ 2x headroom)."
                } else {
                    "${mb(usable)} usable on the app data partition " +
                        "(≥ ${mb(MIN_FREE_BYTES)} headroom)."
                }
            )
        }
        return listOf(result)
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
