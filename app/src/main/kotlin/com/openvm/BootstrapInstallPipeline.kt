package com.openvm

import android.util.Log
import java.io.File

/** Serialize a catalog image (UI hand-off + offline cache round-trip). */
internal fun catalogImageToJson(image: ContainerImageCatalog.Image): org.json.JSONObject =
    org.json.JSONObject().apply {
        put("id", image.id)
        put("version", image.version)
        put("tag", image.tag)
        put("filename", image.filename)
        put("url", image.url)
        put("sha256", image.sha256)
        put("size_bytes", image.sizeBytes)
        put("arch", image.arch)
        put("distro", image.distro)
        put("desktop", image.desktop)
    }

/** Inverse of [catalogImageToJson]; null when the JSON is unusable. */
internal fun catalogImageFromJson(json: org.json.JSONObject): ContainerImageCatalog.Image? {
    return try {
        val url = json.optString("url", "")
        if (url.isBlank()) {
            null
        } else {
            ContainerImageCatalog.Image(
                id = json.optString("id", "default"),
                version = json.optString("version", "0.0.0"),
                tag = json.optString("tag", "v" + json.optString("version", "0.0.0")),
                filename = json.optString("filename", url.substringAfterLast('/')),
                url = url,
                sha256 = json.optString("sha256", ""),
                sizeBytes = json.optLong("size_bytes", 0L),
                arch = json.optString("arch", "aarch64"),
                distro = json.optString("distro", ""),
                desktop = json.optString("desktop", "")
            )
        }
    } catch (_: Exception) {
        null
    }
}

// ── Offline manifest cache ───────────────────────────────────────────────
// GitHub rate-limits the catalog endpoints. Keep the last good manifest in
// filesDir so installs can still start when every source is unreachable.

private fun Bootstrap.manifestCacheFile(): File {
    val dir = File(context.filesDir, "catalog_cache").apply { mkdirs() }
    return File(dir, "manifest.json")
}

private fun Bootstrap.saveManifestToCache(manifest: ContainerImageCatalog.Manifest) {
    try {
        manifestCacheFile().writeText(manifestCacheJson(manifest).toString())
        Log.d(TAG, "Manifest cached for offline use (${manifest.images.size} images)")
    } catch (e: Exception) {
        Log.w(TAG, "Manifest cache save failed: ${e.message}")
    }
}

/**
 * Offline-cache snapshot for [manifest]. Must round-trip through
 * [ContainerImageCatalog.parse] including the operator filters — a cache that
 * drops `hidden_distros`/`hidden_combos` would silently re-offer hidden
 * images whenever GitHub is unreachable.
 */
internal fun manifestCacheJson(manifest: ContainerImageCatalog.Manifest): org.json.JSONObject =
    org.json.JSONObject().apply {
        put("schema", manifest.schema)
        put("images", org.json.JSONArray().apply {
            manifest.images.forEach { put(catalogImageToJson(it)) }
        })
        if (manifest.hiddenDistros.isNotEmpty()) {
            put("hidden_distros", org.json.JSONArray(manifest.hiddenDistros))
        }
        if (manifest.hiddenCombos.isNotEmpty()) {
            put("hidden_combos", org.json.JSONArray(manifest.hiddenCombos))
        }
    }

private fun Bootstrap.loadCachedManifest(): ContainerImageCatalog.Manifest? {
    return try {
        val file = manifestCacheFile()
        if (!file.isFile) null else ContainerImageCatalog.parse(file.readText())
    } catch (e: Exception) {
        Log.w(TAG, "Manifest cache read failed: ${e.message}")
        null
    }
}

/**
 * Fetch the catalog, falling back to the offline copy when every source fails.
 * Throws a clear error when neither is available.
 */
private fun Bootstrap.fetchManifestWithCache(
    callback: Bootstrap.BootstrapCallback
): ContainerImageCatalog.Manifest {
    return try {
        val manifest = ContainerImageCatalog.fetch()
        saveManifestToCache(manifest)
        manifest
    } catch (e: Exception) {
        Log.e(TAG, "Catalog fetch failed — trying offline cache", e)
        val cached = loadCachedManifest()
        if (cached != null && cached.images.isNotEmpty()) {
            callback.onProgress("⚠ No connection — using saved container catalog")
            cached
        } else {
            throw Exception(
                "No container catalog available — check your connection and retry."
            )
        }
    }
}

/**
 * Delete orphan ".tmp"/".mtmp" partial downloads older than 24h from the shared
 * image cache (interrupted installs leave them behind; they waste disk that
 * later installs need for the free-space check).
 */
internal fun Bootstrap.gcOrphanDownloadTemps() {
    try {
        val cacheDir = File(context.filesDir, "rootfs_cache")
        if (!cacheDir.isDirectory) return
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        cacheDir.listFiles()?.forEach { f ->
            if (f.isFile &&
                (f.name.endsWith(".tmp") || f.name.endsWith(".mtmp")) &&
                f.lastModified() in 1..cutoff
            ) {
                if (f.delete()) Log.i(TAG, "GC orphan download temp: ${f.name}")
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "gcOrphanDownloadTemps: ${e.message}")
    }
}

// ── Interruption recovery helpers (pure — unit tested) ───────────────────

/** Free-space floor when the catalog ships no image size (bytes). */
internal const val UNKNOWN_IMAGE_FREE_BYTES = 2L * 1024 * 1024 * 1024

/**
 * Free bytes the image download needs before it starts: the compressed bytes
 * still missing plus ~3× the archive for the extract workspace (same factor
 * as the extract preflight in RestoreArchiveOps.extractBackupIntoRootfs).
 * Bytes already kept in an interrupted ".tmp" count as downloaded, so a retry
 * after "storage full" is not blocked by space the partial already occupies.
 */
internal fun downloadFreeBytesRequired(archiveBytes: Long, keptTmpBytes: Long = 0L): Long {
    if (archiveBytes <= 0) return UNKNOWN_IMAGE_FREE_BYTES
    val kept = keptTmpBytes.coerceIn(0L, archiveBytes)
    return archiveBytes * 4 - kept
}

/** Free bytes the extract stage needs once the archive is already on disk. */
internal fun extractFreeBytesRequired(archiveBytes: Long): Long =
    if (archiveBytes > 0) archiveBytes * 3 else UNKNOWN_IMAGE_FREE_BYTES

/**
 * User-facing shortage line: required vs available plus the next step. The
 * finished steps are kept (".tmp" partial / cached archive), so the user is
 * told a retry will not start over.
 */
internal fun freeSpaceShortageMessage(requiredBytes: Long, usableBytes: Long): String {
    val needMb = requiredBytes / (1024 * 1024)
    val haveMb = usableBytes.coerceAtLeast(0L) / (1024 * 1024)
    return "Not enough free storage. Need ~${needMb} MB, have ${haveMb} MB. " +
        "Free up space and try again — finished steps are kept, so you won't start over."
}

/**
 * Whether the legacy pipeline must (re-)run the rootfs extract stage after a
 * restart. Extract is skipped only when the rootfs on disk looks complete AND
 * the checkpoint does not say the extract was still running: EXTRACT_ROOTFS
 * is written *before* extraction starts, so a process death mid-extract leaves
 * it set with a half-extracted tree that must never be mistaken for a finished
 * rootfs (that used to skip straight to DNS/GUI setup on a broken rootfs).
 */
internal fun legacyNeedsRootfsExtract(
    lastPhase: Bootstrap.InstallPhase,
    hasExtractedRootfs: Boolean
): Boolean = lastPhase == Bootstrap.InstallPhase.EXTRACT_ROOTFS || !hasExtractedRootfs

/**
 * Prebuilt-image and legacy package install pipelines for [Bootstrap].
 */
internal fun Bootstrap.performPrebuiltImageInstall(
    callback: Bootstrap.BootstrapCallback,
    rootfsDir: File,
    containerId: String,
    selectedImage: ContainerImageCatalog.Image? = null
) {
    gcOrphanDownloadTemps()

    // ── Resolve the image ─────────────────────────────────────────────
    // The New Container sheet already fetched the catalog and picked an image;
    // accept it instead of fetching a second time (GitHub rate limits). A
    // re-fetch only happens to verify sha/size when the pick is incomplete.
    val image = if (selectedImage != null) {
        callback.onProgress(
            "Installing ${selectedImage.distro.ifBlank { "Linux" }} ${selectedImage.desktop} " +
                "${selectedImage.tag.ifBlank { selectedImage.version }}"
        )
        if (selectedImage.sha256.isBlank() || selectedImage.sizeBytes <= 0) {
            val manifest = fetchManifestWithCache(callback)
            val match = manifest.images.firstOrNull {
                it.id == selectedImage.id && it.tag == selectedImage.tag
            } ?: manifest.images.firstOrNull { it.filename == selectedImage.filename }
            if (match != null && match.sha256.isNotBlank()) {
                callback.onLogLine(
                    "Catalog verification: ${match.filename} sha256=${match.sha256.take(12)}…"
                )
                match
            } else {
                selectedImage
            }
        } else {
            selectedImage
        }
    } else {
        callback.onProgress("Fetching container catalog…")
        callback.onDownloadProgress("Catalog", 2, 2, 100)
        val manifest = fetchManifestWithCache(callback)
        ContainerImageCatalog.selectImage(
            manifest,
            preferredDistro = selectedDistro,
            preferredDesktop = selectedDE
        )
    }
    // Tag used in card progress status: "Downloading (v1.0.1): 320/780 MB" (% is bar-only)
    val versionLabel = image.tag.ifBlank {
        if (image.version.isNotBlank()) "v${image.version.removePrefix("v")}" else ""
    }
    fun phaseLabel(phase: String): String =
        if (versionLabel.isNotBlank()) "$phase ($versionLabel)" else phase

    callback.onProgress(
        "Installing ${image.distro.ifBlank { "Linux" }} ${image.desktop} $versionLabel" +
            " (${image.sizeBytes / (1024 * 1024)} MB)"
    )
    callback.onLogLine(
        "Catalog image: ${image.filename} $versionLabel sha256=${image.sha256.take(12)}…"
    )

    // ── Checkpoint resume (START_REDELIVER_INTENT after process death) ──
    // download → resume the kept .tmp; extract → restart the extract stage;
    // finalize → skip download/extract entirely and only re-run the idempotent
    // finalize steps on the already-extracted rootfs.
    val resumePhase = getCheckpoint(containerId)
    val rootfsComplete = resumePhase.ordinal >= Bootstrap.InstallPhase.FINALIZE.ordinal &&
        com.openvm.util.TarHardlinkSafeExtract.hasGuestShell(rootfsDir)
    if (rootfsComplete) {
        callback.onProgress("✓ Extracted image found — resuming finalize only")
        callback.onDownloadProgress("Resume", 90, 90, 100)
    } else if (resumePhase != Bootstrap.InstallPhase.NOT_STARTED) {
        callback.onProgress("Resuming interrupted install (${resumePhase.label})…")
        if (resumePhase == Bootstrap.InstallPhase.DOWNLOAD_ROOTFS) {
            callback.onLogLine("Resume: continuing the interrupted image download")
        }
    }

    // Same restore engine as Settings → Restore (toybox symlink + tar extract + validate)
    val engine = ContainerRestoreEngine(context)
    val containerManager = ContainerManager(context)

    if (!rootfsComplete) {
        val cacheDir = File(context.filesDir, "rootfs_cache").apply { mkdirs() }
        val cacheFile = File(cacheDir, image.filename.ifBlank { "container-${image.tag}.tar.gz" })

        val shaOk = cacheFile.exists() &&
            image.sha256.isNotBlank() &&
            fileSha256(cacheFile).equals(image.sha256, ignoreCase = true)

        if (shaOk) {
            callback.onProgress("✓ Using cached image $versionLabel (${cacheFile.length() / (1024 * 1024)} MB)")
            callback.onDownloadProgress(phaseLabel("Image cached"), 70, cacheFile.length(), cacheFile.length())
        } else {
            // Drop our own stale image first — targeted, always safe.
            if (cacheFile.exists()) {
                callback.onProgress("Cached image outdated — re-downloading $versionLabel…")
                cacheFile.delete()
            }
            // Free space before download: the bytes still missing plus the
            // extract workspace (~3× the archive — same factor as the extract
            // preflight). usable == 0 must fail here.
            val keptTmpBytes = File(cacheFile.absolutePath + ".tmp")
                .takeIf { it.isFile }?.length() ?: 0L
            val needBytes = downloadFreeBytesRequired(image.sizeBytes, keptTmpBytes)
            var usable = context.filesDir.usableSpace
            if (usable < needBytes) {
                // One-shot eviction of the shared image cache before giving up —
                // stale downloads used to rot here until every retry failed.
                // (ContainerManager skips the prune while an install is running;
                // the post-failure cleanup in SetupForegroundService prunes for
                // real once this install has ended.)
                callback.onProgress("Low storage — clearing image cache…")
                try {
                    containerManager.pruneRootfsCache()
                } catch (e: Exception) {
                    Log.w(TAG, "pruneRootfsCache: ${e.message}")
                }
                usable = context.filesDir.usableSpace
            }
            if (usable < needBytes) {
                throw Exception(freeSpaceShortageMessage(needBytes, usable))
            }
            saveCheckpoint(containerId, Bootstrap.InstallPhase.DOWNLOAD_ROOTFS)
            callback.onProgress("Downloading container image $versionLabel…")
            // Prebuilt download occupies 3→70% of overall install progress (not legacy 0→35).
            // downloadFile* report overall % via downloadOverallProgress once the band is set,
            // so notification and container-card bars stay in lockstep.
            setDownloadProgressBand(3, 70)
            val relabel = object : Bootstrap.BootstrapCallback by callback {
                override fun onDownloadProgress(
                    fileName: String,
                    progress: Int,
                    current: Long,
                    total: Long
                ) {
                    // progress is already overall in the prebuilt download band
                    callback.onDownloadProgress(phaseLabel("Downloading"), progress, current, total)
                }
            }
            try {
                downloadFileMultiThreaded(image.url, cacheFile, relabel)
            } finally {
                resetDownloadProgressBandToLegacy()
            }
            callback.onDownloadProgress(phaseLabel("Downloading"), 70, cacheFile.length(), cacheFile.length())
        }

        // Verify checksum
        if (image.sha256.isNotBlank()) {
            callback.onProgress("Verifying image $versionLabel…")
            callback.onDownloadProgress(phaseLabel("Verifying"), 72, 72, 100)
            val actual = fileSha256(cacheFile)
            if (!actual.equals(image.sha256, ignoreCase = true)) {
                cacheFile.delete()
                throw Exception(
                    "Image checksum mismatch. Expected ${image.sha256.take(12)}…, got ${actual.take(12)}… — please retry."
                )
            }
            callback.onProgress("✓ Image verified $versionLabel")
            callback.onDownloadProgress(phaseLabel("Verifying"), 75, 75, 100)
        }

        saveCheckpoint(containerId, Bootstrap.InstallPhase.EXTRACT_ROOTFS)

        if (BackupCrypto.isEncryptedName(cacheFile.name) || BackupCrypto.isEncryptedFile(cacheFile)) {
            throw Exception(
                "Encrypted catalog images are not supported in this build. Use an unencrypted .tar.gz image."
            )
        }

        callback.onProgress("Installing container $versionLabel…")
        // current/total = -1: install phase is not a file download — card must not show MB.
        callback.onDownloadProgress(phaseLabel("Installing"), 76, -1L, -1L)
        engine.extractBackupIntoRootfs(
            archive = cacheFile,
            rootfsDir = rootfsDir,
            onProgress = { fraction, message ->
                val overall = overallProgress(76, 94, fraction)
                // User-facing label: "Installing (vX.Y.Z)", not "Restoring"
                callback.onDownloadProgress(phaseLabel("Installing"), overall, -1L, -1L)
                if (fraction == 0f || fraction >= 1f ||
                    message.startsWith("Preparing") ||
                    message.startsWith("Installing")
                ) {
                    callback.onProgress(message)
                }
            },
            isCancelled = { Thread.currentThread().isInterrupted },
            // Catalog images come from the public release pipeline — verify every
            // member path stays inside the rootfs before extracting.
            scanMemberPaths = true
        )
    }

    callback.onProgress("Finishing setup…")
    val ok = engine.validateAndFix(rootfsDir, containerId, containerManager) { line ->
        callback.onLogLine(line)
        if (line.startsWith("!") || line.startsWith("✓") || line.startsWith("⚠")) {
            callback.onProgress(line)
        }
    }
    if (!ok) {
        throw Exception("Installed image failed validation. Please retry install.")
    }

    // Catalog golden images from GitHub: do NOT import bake-host gpu_driver_mode /
    // hw_accel. Production never runs install_desktop_*.sh for end users — only
    // extract + finalize. GPU is rewritten here and again on settings/GUI start.
    engine.applyEmbeddedMetadata(
        rootfsDir,
        containerId,
        containerManager,
        importGpuSettings = false
    ) { line -> callback.onLogLine(line) }

    // Ground-truth username from /home + passwd (do not keep "root" placeholders)
    val resolvedUser = engine.syncContainerUsername(
        rootfsDir, containerId, containerManager,
        onLog = { callback.onLogLine(it) }
    )
    username = resolvedUser

    // Android PRoot cannot use real setuid sudo (NO_NEW_PRIVS) — install a compatible shim
    try {
        engine.installProotHelpers(rootfsDir) { callback.onLogLine(it) }
    } catch (e: Exception) {
        Log.w(TAG, "Proot helpers: ${e.message}")
    }

    saveCheckpoint(containerId, Bootstrap.InstallPhase.FINALIZE)
    callback.onProgress("Finalizing…")
    callback.onDownloadProgress("Finalizing", 95, 95, 100)

    try {
        setupDNS(rootfsDir)
    } catch (e: Exception) {
        Log.w(TAG, "DNS setup after restore: ${e.message}")
    }

    // Drop tarball GPU/launch stamps so first session cannot keep a zink/llvmpipe
    // bake-in from the GitHub image when prefs say Freedreno (or vice versa).
    try {
        val pl = File(rootfsDir, "var/lib/openvm")
        listOf(
            "gpu_driver_mode",
            "launch_script_v28", "launch_script_v27", "launch_script_v26", "launch_script_v25",
            "launch_script_v24", "launch_script_v23", "launch_script_v22", "launch_script_v21",
            "launch_script_v20", "launch_script_v19", "launch_script_v18", "launch_script_v17"
        ).forEach { name -> File(pl, name).delete() }
        File(rootfsDir, "etc/profile.d/openvm-gpu.sh").delete()
    } catch (e: Exception) {
        Log.w(TAG, "clear image GPU stamps: ${e.message}")
    }

    // Re-apply container config (with synced username) so launch scripts match
    val finalConfig = containerManager.getContainer(containerId)
    if (finalConfig != null) {
        applyContainerPreset(finalConfig)
    } else {
        containerPreset?.let { applyContainerPreset(it.copy(username = resolvedUser)) }
    }
    // Always rewrite openvm-launch + /etc/environment + openvm-gpu.sh from
    // local prefs (default auto → probe dri in the restored rootfs). This is the
    // production GPU path for every distro shipped as a prebuilt image.
    try {
        val mode = getConfiguredGpuDriverMode()
        setupGpuEnvConfig(rootfsDir, mode)
        setupDisplayConfig(rootfsDir)
        callback.onLogLine("GPU finalize: mode=$mode → ${resolveGpuDriverModeForRootfs(rootfsDir, mode)}")
    } catch (e: Exception) {
        Log.w(TAG, "setupDisplayConfig after prebuilt restore: ${e.message}")
    }

    val launchScript = File(rootfsDir, "root/launch.sh")
    if (!launchScript.exists()) {
        try {
            File(rootfsDir, "root").mkdirs()
            launchScript.writeText("#!/bin/sh\nexec /usr/local/bin/openvm-launch \"\$@\"\n")
            launchScript.setExecutable(true, false)
            callback.onProgress("✓ Created launch script")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write launch.sh", e)
        }
    }

    clearCheckpoint(containerId)
    val completedContainerId = containerId
    containerPreset = null
    callback.onDownloadProgress("Complete", 100, 100, 100)
    callback.onProgress("✓ Install complete (container $completedContainerId)")
    callback.onSuccess()
}

/** Legacy path: minimal rootfs + live package install under PRoot. */
internal fun Bootstrap.performLegacyPackageInstall(
    callback: Bootstrap.BootstrapCallback,
    rootfsDir: File,
    containerId: String
) {
    gcOrphanDownloadTemps()
    val lastPhase = getCheckpoint(containerId)
    // Alpine bin/sh is guest-absolute symlink to /bin/busybox — host exists() is false
    val hasExtractedRootfs = com.openvm.util.TarHardlinkSafeExtract.hasGuestShell(rootfsDir) ||
        File(rootfsDir, "etc/os-release").exists()

    // A half-extracted rootfs (process died mid-extract) must re-run the extract,
    // never be skipped to DNS/GUI setup as if it were complete.
    if (legacyNeedsRootfsExtract(lastPhase, hasExtractedRootfs)) {
        val containerManager = ContainerManager(context)
        val isXz = getRootfsUrl().endsWith(".xz")

        val cachedTar = containerManager.getCachedRootfs(selectedDistro)
        val rootfsTar: File

        if (cachedTar != null) {
            callback.onProgress("✓ Found cached $selectedDistro rootfs (${cachedTar.length() / (1024 * 1024)} MB)")
            callback.onDownloadProgress(
                "rootfs (cached)",
                Bootstrap.InstallPhase.EXTRACT_ROOTFS.progress,
                cachedTar.length(),
                cachedTar.length()
            )
            rootfsTar = cachedTar
        } else {
            val cachePath = containerManager.getRootfsCachePath(selectedDistro, isXz)
            // Free-space preflight (same rule as the prebuilt path). These
            // tarballs carry no size metadata, so the flat floor applies; a
            // kept ".tmp" is still resumed by downloadFileMultiThreaded.
            val needBytes = downloadFreeBytesRequired(0L)
            val usable = context.filesDir.usableSpace
            if (usable < needBytes) {
                throw Exception(freeSpaceShortageMessage(needBytes, usable))
            }
            callback.onProgress("Downloading $selectedDistro rootfs...")
            saveCheckpoint(containerId, Bootstrap.InstallPhase.DOWNLOAD_ROOTFS)
            downloadFileMultiThreaded(getRootfsUrl(), cachePath, callback)
            rootfsTar = cachePath
        }

        saveCheckpoint(containerId, Bootstrap.InstallPhase.EXTRACT_ROOTFS)

        // Restart the extract on a clean slate — never overlay a half-extracted
        // tree left behind by a process death mid-extract.
        if (rootfsDir.exists() && rootfsDir.listFiles()?.isNotEmpty() == true) {
            callback.onProgress("Clearing partially extracted rootfs…")
            wipePartialRootfs(rootfsDir)
        }
        // Extract workspace preflight: the archive is already on disk, the
        // extracted tree needs ~3× its size.
        val extractBytes = extractFreeBytesRequired(rootfsTar.length())
        val usableForExtract = context.filesDir.usableSpace
        if (usableForExtract < extractBytes) {
            throw Exception(freeSpaceShortageMessage(extractBytes, usableForExtract))
        }

        callback.onProgress("Extracting rootfs (this may take a while)...")
        callback.onDownloadProgress(
            "Extracting rootfs",
            Bootstrap.InstallPhase.EXTRACT_ROOTFS.progress,
            0,
            100
        )
        if (rootfsTar.name.endsWith(".xz")) {
            extractTarXz(rootfsTar, rootfsDir, callback)
        } else {
            extractTarGz(rootfsTar, rootfsDir, callback)
        }
        callback.onDownloadProgress(
            "Extracting rootfs",
            Bootstrap.InstallPhase.SETUP_DNS.progress,
            100,
            100
        )

        saveCheckpoint(containerId, Bootstrap.InstallPhase.SETUP_DNS)
    } else if (hasExtractedRootfs) {
        callback.onProgress("✓ Rootfs already extracted — resuming from checkpoint")
        callback.onDownloadProgress("Resume", Bootstrap.InstallPhase.SETUP_DNS.progress, 48, 100)
    }

    if (lastPhase.ordinal < Bootstrap.InstallPhase.RUN_INSTALL_SCRIPT.ordinal) {
        setupDNS(rootfsDir)
        saveCheckpoint(containerId, Bootstrap.InstallPhase.RUN_INSTALL_SCRIPT)
    }

    setupGUI(callback)
}
