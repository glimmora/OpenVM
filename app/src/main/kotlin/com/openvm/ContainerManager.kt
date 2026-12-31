package com.openvm

import android.content.Context
import android.util.Log
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Manages multiple Linux container installations.
 *
 * Each container lives in its own directory under `filesDir/containers/<id>/rootfs`.
 * Container metadata is persisted in SharedPreferences as JSON.
 *
 * On first launch after upgrading from the legacy single-rootfs layout,
 * the existing installation is automatically migrated into the container system.
 */
class ContainerManager(private val context: Context) {
    companion object {
        private const val TAG = "ContainerManager"
        private const val PREFS_NAME = "linux_go_containers"
        private const val KEY_CONTAINERS = "containers"
        private const val MAX_CONTAINERS = 20

        private const val CLONE_MARGIN_BYTES = 200L * 1024 * 1024 // 200 MB safety margin

        /** SharedPreferences file holding per-container user settings. */
        private const val CONTAINER_SETTINGS_TEMPLATE = "container_%s_settings"

        /** SharedPreferences file with cached per-container stats (keyed `<id>_*`). */
        private const val STATS_CACHE_PREFS = "container_stats_cache"

        /** Shared session-state prefs ("active_container_id" lives here). */
        private const val STATE_PREFS = "openvm_state"

        /**
         * A fresh 8-char container id that collides with neither a registered
         * container nor a leftover on-disk container directory. Restore wipes
         * `containers/<id>/rootfs` before extracting, so a colliding random id
         * would destroy an existing environment — the "restore always creates a
         * new container" guarantee depends on this check.
         */
        internal fun freshContainerId(
            existingIds: Set<String>,
            containersDir: File?,
            idGenerator: () -> String = { UUID.randomUUID().toString().take(8) }
        ): String {
            var id = idGenerator()
            while (id in existingIds || (containersDir != null && File(containersDir, id).exists())) {
                id = idGenerator()
            }
            return id
        }

        /**
         * Best-effort recursive delete that never throws [AssertionError] from
         * Kotlin's file walk. Returns true if [root] no longer exists.
         */
        @JvmStatic
        fun safeDeleteRecursively(root: File): Boolean {
            if (!root.exists()) return true
            return try {
                deleteTreeSafely(root)
                !root.exists()
            } catch (t: Throwable) {
                Log.e(TAG, "safeDeleteRecursively failed: ${root.absolutePath}", t)
                !root.exists()
            }
        }

        private fun deleteTreeSafely(file: File): Boolean {
            if (file.isDirectory) {
                val children = try {
                    file.listFiles()
                } catch (_: Throwable) {
                    null
                }
                if (children != null) {
                    for (child in children) {
                        deleteTreeSafely(child)
                    }
                }
            }
            return try {
                file.delete() || !file.exists()
            } catch (_: Throwable) {
                !file.exists()
            }
        }

        /**
         * Mirror of `MainActivity.isGuestRuntimeRunning()` — probes the classic
         * proot / tawcroot guest runtimes without needing an Activity. Used by
         * [cloneContainer] and the backup service to refuse work on live sessions.
         */
        @JvmStatic
        fun isGuestRuntimeProcessAlive(): Boolean {
            return isProcessNameRunning("libproot.so") ||
                isProcessNameRunning("libtawcroot.so") ||
                isProcessNameRunning("proot") ||
                isProcessNameRunning("tawcroot")
        }

        private fun isProcessNameRunning(name: String): Boolean {
            return try {
                val process = Runtime.getRuntime().exec(arrayOf("pgrep", "-f", name))
                val line = process.inputStream.bufferedReader().readLine()
                process.inputStream.close()
                process.waitFor()
                !line.isNullOrBlank()
            } catch (_: Exception) {
                false
            }
        }

        /** True while the app's `:x11` / `:wayland` display-server processes exist. */
        private fun isDisplayServerProcessAlive(ctx: Context): Boolean {
            return try {
                val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                am.runningAppProcesses?.any {
                    it.processName == ctx.packageName + ":x11" ||
                        it.processName == ctx.packageName + ":wayland"
                } == true
            } catch (_: Exception) {
                false
            }
        }

        /**
         * True when a live Linux session is attached to [containerId].
         *
         * Probes (in order): the session keep-alive foreground service state, the
         * persisted `active_container_id` combined with the display-server process,
         * and the persisted id combined with a guest-runtime pgrep probe. Safe to
         * call from any Context (service / activity / worker).
         */
        @JvmStatic
        fun isContainerSessionActive(ctx: Context, containerId: String): Boolean {
            if (containerId.isBlank()) return false
            try {
                if (SessionKeepAliveService.isRunning && containerId == SessionKeepAliveService.activeContainerId) {
                    return true
                }
            } catch (_: Exception) {
            }
            val activeId = try {
                ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
                    .getString("active_container_id", null)
            } catch (_: Exception) {
                null
            }
            if (activeId == containerId) {
                if (isDisplayServerProcessAlive(ctx)) return true
                if (isGuestRuntimeProcessAlive()) return true
            }
            return false
        }

        /**
         * Recursive copy that preserves symlinks (as symlinks), the executable
         * bit (from `source.canExecute()`), r/w flags and lastModified timestamps.
         * Sockets/FIFOs are skipped (a clone, like a backup, must not carry them).
         *
         * @return number of regular-file bytes copied (excludes symlinks).
         */
        @JvmStatic
        fun copyTreePreservingFlags(source: File, target: File): Long {
            var copiedBytes = 0L
            source.walkTopDown().forEach { src ->
                val rel = try {
                    src.relativeTo(source).path
                } catch (_: Exception) {
                    return@forEach
                }
                if (rel.isEmpty()) return@forEach
                val dest = File(target, rel)
                val path = src.toPath()
                val isLink = try {
                    java.nio.file.Files.isSymbolicLink(path)
                } catch (_: Exception) {
                    false
                }
                if (isLink) {
                    try {
                        dest.parentFile?.mkdirs()
                        if (dest.exists()) dest.delete()
                        val linkTarget = java.nio.file.Files.readSymbolicLink(path)
                        java.nio.file.Files.createSymbolicLink(dest.toPath(), linkTarget)
                    } catch (e: Exception) {
                        // SELinux/edge cases: fall back to dereferenced copy when the
                        // link target exists inside the tree, otherwise skip.
                        try {
                            if (src.isFile) {
                                dest.parentFile?.mkdirs()
                                java.nio.file.Files.copy(
                                    path, dest.toPath(),
                                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                                )
                            } else {
                                Log.w(TAG, "copyTree: skipping unresolvable symlink ${src.absolutePath}: ${e.message}")
                            }
                        } catch (_: Exception) {
                        }
                    }
                    return@forEach
                }
                if (src.isDirectory) {
                    dest.mkdirs()
                } else if (src.isFile) {
                    dest.parentFile?.mkdirs()
                    java.nio.file.Files.copy(
                        path, dest.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING
                    )
                    copiedBytes += src.length()
                } else {
                    // Socket / FIFO / device — never clone.
                    return@forEach
                }
                try {
                    if (src.canExecute()) dest.setExecutable(true, false)
                    if (src.canRead()) dest.setReadable(true, false)
                    if (src.canWrite()) dest.setWritable(true, false)
                    dest.setLastModified(src.lastModified())
                } catch (_: Exception) {
                }
            }
            return copiedBytes
        }

        /** On-disk size of a rootfs: regular files only, skipping the volatile
         *  tmp/run/proc/sys/dev trees (same exclusions the backup tar uses). */
        private fun rootfsDiskSize(rootfs: File): Long {
            var size = 0L
            val rootPath = rootfs.absolutePath
            val stack = ArrayDeque<File>()
            stack.addLast(rootfs)
            while (stack.isNotEmpty()) {
                val dir = stack.removeLast()
                val kids = try {
                    dir.listFiles()
                } catch (_: Exception) {
                    null
                } ?: continue
                for (f in kids) {
                    try {
                        val p = f.toPath()
                        if (java.nio.file.Files.isSymbolicLink(p)) continue
                        val rel = f.absolutePath.removePrefix(rootPath).trimStart('/')
                        if (rel.startsWith("tmp/") || rel.startsWith("run/") ||
                            rel.startsWith("proc/") || rel.startsWith("sys/") ||
                            rel.startsWith("dev/") || rel == "tmp" || rel == "run" ||
                            rel == "proc" || rel == "sys" || rel == "dev" ||
                            rel.startsWith("var/run/")
                        ) {
                            continue
                        }
                        if (f.isDirectory) stack.addLast(f) else size += f.length()
                    } catch (_: Exception) {
                    }
                }
            }
            return size
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // ── CRUD ─────────────────────────────────────────────────────────────────

    fun getContainers(): List<ContainerConfig> {
        val raw = prefs.getString(KEY_CONTAINERS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { ContainerConfig.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse containers", e)
            emptyList()
        }
    }

    fun getContainer(id: String): ContainerConfig? {
        return getContainers().find { it.id == id }
    }

    fun addContainer(config: ContainerConfig): Boolean {
        val list = getContainers().toMutableList()
        if (list.size >= MAX_CONTAINERS) {
            Log.w(TAG, "Max containers ($MAX_CONTAINERS) reached")
            return false
        }
        list.add(config)
        saveContainers(list)

        // Pre-create the container directory
        val dir = File(getContainerRootfsPath(config.id))
        if (!dir.exists()) dir.mkdirs()
        return true
    }

    fun updateContainer(config: ContainerConfig) {
        val list = getContainers().toMutableList()
        val idx = list.indexOfFirst { it.id == config.id }
        if (idx >= 0) {
            list[idx] = config
            saveContainers(list)
        }
    }

    /**
     * Mark a container as fully installed and persist immediately.
     * Also accepts disk evidence (root/launch.sh) so a completed setup that
     * missed the SUCCESS path still becomes READY on the home card.
     *
     * @return the updated container list after save (never stale apply()-raced data)
     */
    fun markInstalled(id: String): List<ContainerConfig> {
        val list = getContainers().toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) {
            Log.w(TAG, "markInstalled: container $id not found")
            return list
        }
        val current = list[idx]
        if (!current.isInstalled) {
            list[idx] = current.copy(isInstalled = true)
            saveContainers(list)
            Log.i(TAG, "markInstalled: $id → isInstalled=true")
        }
        return list
    }

    /**
     * Scan rootfs for launch.sh and flip isInstalled for any ready containers
     * whose prefs flag was never set (e.g. SUCCESS broadcast missed / apply race).
     * @return true if any container was updated
     */
    fun reconcileInstalledFlags(): Boolean {
        val list = getContainers().toMutableList()
        var changed = false
        for (i in list.indices) {
            val c = list[i]
            if (!c.isInstalled && isContainerInstalled(c.id)) {
                list[i] = c.copy(isInstalled = true)
                changed = true
                Log.i(TAG, "reconcileInstalledFlags: ${c.id} has launch.sh → marked installed")
            }
        }
        if (changed) saveContainers(list)
        return changed
    }

    fun removeContainer(id: String) {
        val list = getContainers().toMutableList()
        list.removeAll { it.id == id }
        saveContainers(list)

        // Audit fix: the per-container settings prefs ("container_<id>_settings") held
        // user data (name, orientation, gpu driver, …) and were never cleared — data
        // residue survived deletion and could leak into a future container with a
        // colliding id. Also drop cached stats and any stale active-session pointer.
        try {
            context.getSharedPreferences(CONTAINER_SETTINGS_TEMPLATE.format(id), Context.MODE_PRIVATE)
                .edit().clear().commit()
        } catch (t: Throwable) {
            Log.w(TAG, "clear container settings prefs failed: ${t.message}")
        }
        try {
            val stats = context.getSharedPreferences(STATS_CACHE_PREFS, Context.MODE_PRIVATE)
            stats.edit()
                .remove("${id}_storage_used")
                .remove("${id}_storage_total")
                .remove("${id}_ram_used")
                .remove("${id}_ram_total")
                .remove("${id}_system_storage_used")
                .remove("${id}_system_ram_used")
                .apply()
        } catch (_: Exception) {
        }
        try {
            val state = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
            if (id == state.getString("active_container_id", null)) {
                state.edit().remove("active_container_id").apply()
            }
        } catch (_: Exception) {
        }

        // Delete the rootfs directory in a background thread.
        // Never use Kotlin's File.deleteRecursively() here: it can throw AssertionError
        // ("rootDir must be verified to be directory beforehand") when a path is not a
        // directory or races with a concurrent delete — AssertionError is an Error, so
        // catch (Exception) does not stop a process-killing uncaught exception.
        Thread {
            try {
                val containerDir = File(context.filesDir, "containers/$id")
                if (safeDeleteRecursively(containerDir)) {
                    Log.d(TAG, "Deleted container directory: ${containerDir.absolutePath}")
                } else {
                    Log.w(TAG, "Partial delete of container directory: ${containerDir.absolutePath}")
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to delete container $id", t)
            }
        }.start()
    }

    fun canAddMore(): Boolean = getContainers().size < MAX_CONTAINERS

    // ── Clone ─────────────────────────────────────────────────────────────────

    /**
     * Clone an existing container: full rootfs copy (symlinks + exec bits +
     * timestamps preserved) into a brand-new container with a fresh UUID id.
     *
     * Contract (used by the container settings UI):
     * - Refuses while the SOURCE container's session is running.
     * - Refuses when free space < source rootfs size + 200 MB margin.
     * - Copies atomically via a `.cloning-tmp` directory renamed into place.
     * - Config: username / guiMode / distro / de / wm / software / installRecommends
     *   are carried over; `createdAt` is now, name is `[newName]` or "<name> (copy)",
     *   install state is NOT marked failed, and stats start clean.
     *
     * @return [Result.success] with the new container id, or [Result.failure] with a
     *         user-readable message.
     */
    fun cloneContainer(id: String, newName: String? = null): Result<String> {
        val source = getContainer(id)
        if (source == null) {
            return Result.failure(IllegalArgumentException("Container not found"))
        }
        if (!canAddMore()) {
            return Result.failure(IllegalStateException("Maximum number of containers ($MAX_CONTAINERS) reached"))
        }

        val sourceRootfs = File(getContainerRootfsPath(id))
        if (!sourceRootfs.isDirectory) {
            return Result.failure(IllegalStateException("The container has no filesystem to clone yet"))
        }

        // (a) Never clone a rootfs that a live session is mutating.
        if (isContainerSessionActive(context, id)) {
            return Result.failure(
                IllegalStateException("Stop the running session for this container before cloning it")
            )
        }

        // Also refuse while an install/restore is in flight — the source rootfs
        // could be half-written (the install service does not target a specific
        // container probe from here, so any active install blocks cloning).
        val installBusy = try {
            SetupForegroundService.isRunningStatic || BackupRestoreService.isRunning
        } catch (_: Exception) {
            false
        }
        if (installBusy) {
            return Result.failure(
                IllegalStateException("Wait for the running install/backup operation to finish before cloning")
            )
        }

        // (b) Disk headroom: usable >= source size + 200 MB.
        val sourceSize = rootfsDiskSize(sourceRootfs)
        val usable = try {
            context.filesDir.usableSpace
        } catch (_: Exception) {
            -1L
        }
        if (usable >= 0 && usable < sourceSize + CLONE_MARGIN_BYTES) {
            val needMb = (sourceSize + CLONE_MARGIN_BYTES) / (1024 * 1024)
            val haveMb = usable / (1024 * 1024)
            return Result.failure(
                IllegalStateException("Not enough free storage to clone. Need ~${needMb} MB, have ${haveMb} MB.")
            )
        }

        // (e) Atomic staging: copy into `.cloning-tmp-<newId>`, rename on success.
        // Collision-free id (registry + on-disk) — a colliding random id would
        // make the final rename clobber an existing container's rootfs.
        val containersDir = File(context.filesDir, "containers")
        val newId = freshContainerId(
            existingIds = getContainers().map { it.id }.toSet(),
            containersDir = containersDir
        )
        val tmpDir = File(containersDir, ".cloning-tmp-$newId")
        val finalDir = File(containersDir, newId)

        try {
            if (tmpDir.exists()) safeDeleteRecursively(tmpDir)
            val tmpRootfs = File(tmpDir, "rootfs")
            if (!tmpRootfs.mkdirs()) {
                return Result.failure(IOException("Could not create staging directory for the clone"))
            }

            Log.i(TAG, "cloneContainer: ${source.name} ($id) → $newId (${sourceSize / (1024 * 1024)} MB)")
            val copied = copyTreePreservingFlags(sourceRootfs, tmpRootfs)
            Log.i(TAG, "cloneContainer: copied ${copied / (1024 * 1024)} MB of files into staging")

            if (!tmpDir.renameTo(finalDir)) {
                throw IOException("Could not move the cloned container into place")
            }

            // (d) Config: identity carried over, fresh bookkeeping. Using source.copy()
            // keeps every config field (username, identityMode, hostname, defaultShell,
            // defaultUser, accountProvisioned, rootPasswordSet, …) in sync with future
            // ContainerConfig additions; only the clone-specific bits are overridden.
            // installFailed is explicitly reset — a clone starts from a clean state.
            val clone = source.copy(
                id = newId,
                name = (newName?.trim()?.takeIf { it.isNotEmpty() }) ?: "${source.name} (copy)",
                createdAt = System.currentTimeMillis(),
                installFailed = false
            )
            if (!addContainer(clone)) {
                safeDeleteRecursively(finalDir)
                return Result.failure(IllegalStateException("Maximum number of containers ($MAX_CONTAINERS) reached"))
            }

            // Per-container settings (username identity, shell/hostname display prefs,
            // orientation, gpu driver mode, …) travel with the clone; stats do not.
            try {
                val srcPrefs = context.getSharedPreferences(
                    CONTAINER_SETTINGS_TEMPLATE.format(id), Context.MODE_PRIVATE
                )
                val dstPrefs = context.getSharedPreferences(
                    CONTAINER_SETTINGS_TEMPLATE.format(newId), Context.MODE_PRIVATE
                )
                val editor = dstPrefs.edit()
                srcPrefs.all.forEach { (key, value) ->
                    when (value) {
                        is String -> editor.putString(key, value)
                        is Int -> editor.putInt(key, value)
                        is Long -> editor.putLong(key, value)
                        is Float -> editor.putFloat(key, value)
                        is Boolean -> editor.putBoolean(key, value)
                        is Set<*> ->
                            @Suppress("UNCHECKED_CAST")
                            (value as? Set<String>)?.let { editor.putStringSet(key, it) }
                    }
                }
                editor.commit()
            } catch (t: Throwable) {
                Log.w(TAG, "cloneContainer: settings copy failed: ${t.message}")
            }
            // Stats reset: ensure the new id has zero cached stats.
            try {
                context.getSharedPreferences(STATS_CACHE_PREFS, Context.MODE_PRIVATE).edit()
                    .remove("${newId}_storage_used")
                    .remove("${newId}_storage_total")
                    .remove("${newId}_ram_used")
                    .remove("${newId}_ram_total")
                    .remove("${newId}_system_storage_used")
                    .remove("${newId}_system_ram_used")
                    .apply()
            } catch (_: Exception) {
            }

            Log.i(TAG, "cloneContainer: success → ${clone.name} ($newId)")
            return Result.success(newId)
        } catch (t: Throwable) {
            Log.e(TAG, "cloneContainer failed", t)
            safeDeleteRecursively(tmpDir)
            return Result.failure(
                IllegalStateException(t.message ?: "Clone failed: ${t.javaClass.simpleName}")
            )
        }
    }

    // ── Rootfs cache maintenance ──────────────────────────────────────────────

    /**
     * Evict LRU rootfs cache archives, keeping the [keepLast] newest by
     * lastModified. Also removes orphan staging files (>24 h old) that do not
     * belong to a running install/restore.
     *
     * Contract: called by the install flow when disk space runs low or after a
     * failed install.
     *
     * @return total bytes freed.
     */
    fun pruneRootfsCache(keepLast: Int = 2): Long {
        val keep = keepLast.coerceAtLeast(0)
        val cacheDir = getRootfsCacheDir()
        val files = try {
            cacheDir.listFiles()?.filter { it.isFile } ?: emptyList()
        } catch (_: Exception) {
            return 0L
        }
        if (files.isEmpty()) return 0L

        // Never yank a tarball from under a live install/backup/restore.
        val busy = try {
            SetupForegroundService.isRunningStatic || BackupRestoreService.isRunning
        } catch (_: Exception) {
            false
        }
        if (busy) {
            Log.i(TAG, "pruneRootfsCache skipped — install/backup service is running")
            return 0L
        }

        var freed = 0L
        val archives = files
            .filter { it.name.endsWith(".tar.gz") || it.name.endsWith(".tar.xz") }
            .sortedByDescending { it.lastModified() }

        // LRU eviction: everything past the newest `keep` archives goes.
        for (i in keep until archives.size) {
            val victim = archives[i]
            val len = victim.length()
            if (victim.delete()) {
                freed += len
                Log.i(TAG, "pruneRootfsCache: evicted LRU ${victim.name} (${len / (1024 * 1024)} MB)")
            }
        }

        // Orphan sweep: any file that is not a rootfs archive and older than 24 h
        // is leftover staging from a dead operation — not part of an active install
        // (guarded by `busy` above).
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000L
        val archiveNames = archives.take(keep).map { it.name }.toHashSet()
        for (f in files) {
            if (f.name in archiveNames) continue
            if (!f.name.endsWith(".tar.gz") && !f.name.endsWith(".tar.xz") &&
                f.lastModified() < cutoff
            ) {
                val len = f.length()
                if (f.delete()) {
                    freed += len
                    Log.i(TAG, "pruneRootfsCache: removed orphan ${f.name}")
                }
            }
        }

        if (freed > 0) {
            Log.i(TAG, "pruneRootfsCache: freed ${freed / (1024 * 1024)} MB (keepLast=$keep)")
        }
        return freed
    }

    // ── Paths ────────────────────────────────────────────────────────────────

    /** Root filesystem path for a container */
    fun getContainerRootfsPath(id: String): String {
        return File(context.filesDir, "containers/$id/rootfs").absolutePath
    }

    /** Base directory for a container (parent of rootfs) */
    fun getContainerBasePath(id: String): String {
        return File(context.filesDir, "containers/$id").absolutePath
    }

    /** Shared cache directory for downloaded rootfs tarballs.
     *  Allows cross-container reuse: e.g. Alpine+XFCE and Alpine+MATE
     *  share the same downloaded rootfs.tar.xz */
    fun getRootfsCacheDir(): File {
        val dir = File(context.filesDir, "rootfs_cache")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Get the cached rootfs tarball path for a distro (null if not cached) */
    fun getCachedRootfs(distro: String): File? {
        val cacheDir = getRootfsCacheDir()
        // Check for both .tar.xz and .tar.gz
        val xz = File(cacheDir, "${distro}_rootfs.tar.xz")
        val gz = File(cacheDir, "${distro}_rootfs.tar.gz")

        val extractionUtils = com.openvm.util.ExtractionUtils(context)

        if (xz.exists()) {
            if (xz.length() > 0 && extractionUtils.isArchiveValid(xz)) {
                return xz
            } else {
                Log.w("ContainerManager", "Deleting corrupted/incomplete cached xz rootfs: ${xz.absolutePath}")
                xz.delete()
            }
        }

        if (gz.exists()) {
            if (gz.length() > 0 && extractionUtils.isArchiveValid(gz)) {
                return gz
            } else {
                Log.w("ContainerManager", "Deleting corrupted/incomplete cached gz rootfs: ${gz.absolutePath}")
                gz.delete()
            }
        }

        return null
    }

    /** Get the path where a rootfs tarball should be cached for a distro */
    fun getRootfsCachePath(distro: String, isXz: Boolean): File {
        val ext = if (isXz) "tar.xz" else "tar.gz"
        return File(getRootfsCacheDir(), "${distro}_rootfs.$ext")
    }

    /** Check if a container's rootfs is fully installed (has launch.sh / launcher) */
    fun isContainerInstalled(id: String): Boolean {
        val rootfs = File(getContainerRootfsPath(id))
        if (!rootfs.isDirectory) return false
        // Primary: Bootstrap writes root/launch.sh after the install script finishes.
        if (File(rootfs, "root/launch.sh").exists()) return true
        // Fallback signals used if launch.sh write was skipped/failed after a full install.
        if (File(rootfs, "usr/local/bin/openvm-launch").exists()) return true
        // Arch/Debian/Alpine: guest shell present AND a common DE session binary installed.
        // Alpine bin/sh → /bin/busybox (guest-absolute); host File.exists() is false.
        val hasShell = com.openvm.util.TarHardlinkSafeExtract.hasGuestShell(rootfs)
        val hasDesktop =
            File(rootfs, "usr/bin/xfce4-session").exists() ||
            File(rootfs, "usr/bin/mate-session").exists() ||
            File(rootfs, "usr/bin/startplasma-x11").exists() ||
            File(rootfs, "usr/bin/lxqt-session").exists() ||
            File(rootfs, "usr/bin/startxfce4").exists()
        return hasShell && hasDesktop
    }

    /** Check if any container is installed and ready to use */
    fun isAnyContainerInstalled(): Boolean {
        return getContainers().any { it.isInstalled && isContainerInstalled(it.id) }
    }

    // ── Legacy Migration ─────────────────────────────────────────────────────

    /**
     * Migrate the legacy single-rootfs installation (`filesDir/rootfs`) into
     * the new container system. Called once on app startup.
     *
     * If `filesDir/rootfs` exists AND no containers are registered, we:
     * 1. Generate a new container ID
     * 2. Move `rootfs` → `containers/<id>/rootfs`
     * 3. Register the container with default config
     */
    fun migrateLegacyIfNeeded() {
        val legacyRootfs = File(context.filesDir, "rootfs")
        val legacyLaunch = File(legacyRootfs, "root/launch.sh")

        // Only migrate if legacy rootfs exists AND we have no containers yet
        if (!legacyRootfs.exists() || getContainers().isNotEmpty()) return

        Log.i(TAG, "Detected legacy rootfs — migrating to container system")

        val id = UUID.randomUUID().toString().take(8)
        val containerDir = File(context.filesDir, "containers/$id")
        containerDir.mkdirs()

        try {
            // Move the rootfs directory
            val newRootfs = File(containerDir, "rootfs")
            val success = legacyRootfs.renameTo(newRootfs)

            if (success) {
                // Read saved settings to detect the distro/DE from the old installation
                val settingsPrefs = context.getSharedPreferences("openvm_settings", Context.MODE_PRIVATE)
                val customName = settingsPrefs.getString("setup_name", "") ?: ""

                val config = ContainerConfig(
                    id = id,
                    distro = "alpine", // Legacy was always Alpine
                    de = "xfce4", // Legacy was always XFCE
                    wm = "none",
                    name = customName.ifEmpty { "Alpine / XFCE" },
                    username = "OpenVM",
                    software = emptyList(),
                    createdAt = System.currentTimeMillis(),
                    isInstalled = legacyLaunch.exists() || File(newRootfs, "root/launch.sh").exists()
                )
                addContainer(config)
                Log.i(TAG, "Legacy rootfs migrated to container $id")
            } else {
                Log.e(TAG, "Failed to rename legacy rootfs to container directory")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Legacy migration failed", e)
        }
    }

    // ── Create a new container config ────────────────────────────────────────

    fun createNewContainer(
        distro: String,
        de: String,
        wm: String,
        software: List<String>,
        username: String = "OpenVM",
        // Explicit account choice from the install wizard: provisioning creates
        // this name instead of adopting an image-baked account.
        defaultUser: String? = null,
        customName: String? = null,
        installRecommends: Boolean = false,
        guiMode: String = "x11",
        userType: String = ContainerConfig.USER_TYPE_SUDO
    ): ContainerConfig {
        // Collision-free: restore extracts into containers/<id>/rootfs after a
        // wipe, so an id already owned by another container must never be reused.
        val id = freshContainerId(
            existingIds = getContainers().map { it.id }.toHashSet(),
            containersDir = File(context.filesDir, "containers")
        )
        val name = customName ?: "${ContainerConfig.distroLabel(distro)} / ${ContainerConfig.deLabel(de)}"
        return ContainerConfig(
            id = id,
            distro = distro,
            de = de,
            wm = wm,
            name = name,
            username = username,
            defaultUser = defaultUser,
            software = software,
            createdAt = System.currentTimeMillis(),
            isInstalled = false,
            installRecommends = installRecommends,
            guiMode = guiMode,
            userType = userType
        )
    }

    // ── Clone an existing container ────────────────────────────────────────

    /**
     * Clone an installed container: copy the rootfs tree and per-container
     * settings into a fresh container entry. The heavy file-tree copy is
     * delegated to [ContainerCloneOps] (progress + disk-space gate + cleanup).
     *
     * Refuses when the source is missing, not installed, currently running a
     * session, or when the container limit ([MAX_CONTAINERS]) is reached.
     *
     * @param sourceId id of the installed container to clone
     * @param customName display name for the clone (null → "<source name> (copy)")
     * @param onProgress 0f..1f copy progress, invoked from the worker thread
     * @return the new [ContainerConfig], or null when the clone was refused/failed
     */
    fun cloneContainer(
        sourceId: String,
        customName: String? = null,
        onProgress: (Float) -> Unit
    ): ContainerConfig? {
        val source = getContainer(sourceId) ?: return null
        if (!source.isInstalled || !isContainerInstalled(sourceId)) return null
        if (!canAddMore()) return null

        // Never clone a container whose session is live — the rootfs would be
        // mutated while we walk it.
        val statePrefs = context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
        if (statePrefs.getString("active_container_id", null) == sourceId) return null

        val clone = ContainerConfig(
            // Collision-free against the registry and leftover on-disk dirs —
            // clone copies into containers/<id>/rootfs, same wipe risk as restore.
            id = freshContainerId(
                existingIds = getContainers().map { it.id }.toSet(),
                containersDir = File(context.filesDir, "containers")
            ),
            distro = source.distro,
            de = source.de,
            wm = source.wm,
            name = customName ?: "${source.name} (copy)",
            username = source.username,
            software = source.software,
            createdAt = System.currentTimeMillis(),
            isInstalled = true,
            installRecommends = source.installRecommends,
            guiMode = source.guiMode,
            userType = source.userType
        )

        // Copy the rootfs tree first; only register the clone when the copy succeeded.
        val ok = try {
            ContainerCloneOps.copyRootfs(
                File(getContainerRootfsPath(sourceId)),
                File(getContainerRootfsPath(clone.id)),
                onProgress
            )
        } catch (t: Throwable) {
            Log.e(TAG, "cloneContainer: rootfs copy failed", t)
            false
        }
        if (!ok) {
            safeDeleteRecursively(File(getContainerBasePath(clone.id)))
            return null
        }

        // Register first, copy settings second: when addContainer refuses (the
        // container limit raced between the canAddMore() check above and here)
        // no orphaned settings prefs survive for the unregistered clone id.
        if (!addContainer(clone)) {
            safeDeleteRecursively(File(getContainerBasePath(clone.id)))
            return null
        }

        // Copy per-container settings (display name, GPU driver, resolution, …)
        val sourcePrefs = context.getSharedPreferences("container_${source.id}_settings", Context.MODE_PRIVATE)
        val clonePrefs = context.getSharedPreferences("container_${clone.id}_settings", Context.MODE_PRIVATE)
        val sourceEntries = sourcePrefs.all
        if (sourceEntries.isNotEmpty()) {
            val editor = clonePrefs.edit()
            for ((key, value) in sourceEntries) {
                if (key == GuestAccountManager.PREF_GUEST_PASSWORD) {
                    // Never copy a pending plaintext password: the cloned
                    // rootfs already carries the provisioned account, so the
                    // pref would never be consumed — only leaked.
                    continue
                }
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> ->
                        @Suppress("UNCHECKED_CAST")
                        (value as? Set<String>)?.let { editor.putStringSet(key, it) }
                    else -> {}
                }
            }
            editor.commit()
        }

        return clone
    }

    // ── Internal ─────────────────────────────────────────────────────────────

    private fun saveContainers(list: List<ContainerConfig>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        // commit() so immediate getContainers() after update/markInstalled sees
        // the new isInstalled flag (apply() is async and caused READY-button races).
        prefs.edit().putString(KEY_CONTAINERS, arr.toString()).commit()
    }
}
