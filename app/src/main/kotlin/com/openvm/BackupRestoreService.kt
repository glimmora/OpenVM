package com.openvm

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

class BackupRestoreService : Service() {

    companion object {
        const val TAG = "BackupRestoreService"

        const val CHANNEL_BACKUP_RESTORE = "openvm_backup_restore"
        const val NOTIF_ID = 2001

        /** Separate id so a busy notice never replaces the ongoing FGS progress notification. */
        const val NOTIF_ID_BUSY = 2002

        const val ACTION_BACKUP_TO_URI = "com.openvm.action.BACKUP_TO_URI"
        const val ACTION_START_RESTORE = "com.openvm.action.START_RESTORE"
        const val ACTION_ABORT = "com.openvm.action.ABORT"

        const val BROADCAST_START = "lm.backup_restore.START"
        const val BROADCAST_PROGRESS = "lm.backup_restore.PROGRESS"
        const val BROADCAST_COMPLETE = "lm.backup_restore.COMPLETE"

        const val EXTRA_OPERATION = "operation" // "backup" or "restore"
        const val EXTRA_SUCCESS = "success"
        const val EXTRA_MESSAGE = "message"

        const val EXTRA_CONTAINER_ID = "container_id"
        const val EXTRA_BACKUP_NAME = "backup_name"
        const val EXTRA_BACKUP_FILE_PATH = "backup_file_path"
        const val EXTRA_ORIGINAL_NAME = "original_name"
        const val EXTRA_BACKUP_PASSWORD_TOKEN = "backup_password_token"
        const val EXTRA_TARGET_URI = "target_uri"

        /** Buffer used to stream the staged archive into the SAF target. */
        const val EXPORT_BUFFER_BYTES = 64 * 1024

        /** Large temp archives a killed process can leave behind in cache. */
        internal val STALE_TEMP_PREFIXES = listOf(
            "backup_stage_",
            "restore_decrypted_",
            "restore_stage_"
        )

        /** Files newer than this may belong to an operation starting right now. */
        internal const val STALE_TEMP_MAX_AGE_MS = 30L * 60L * 1000L

        /**
         * Delete staged/decrypted archives a dead run left in [cacheDir] (partial
         * GB-sized files nothing else owns). Age-gated so the hand-off files of an
         * operation that is starting at this very moment always survive.
         */
        internal fun cleanupStaleOperationFiles(
            cacheDir: File,
            nowMs: Long = System.currentTimeMillis()
        ): Int {
            val files = try {
                cacheDir.listFiles()
            } catch (_: Exception) {
                null
            } ?: return 0
            var removed = 0
            for (f in files) {
                if (!f.isFile) continue
                if (STALE_TEMP_PREFIXES.none { f.name.startsWith(it) }) continue
                if (nowMs - f.lastModified() < STALE_TEMP_MAX_AGE_MS) continue
                try {
                    if (f.delete()) removed++
                } catch (_: Exception) {
                }
            }
            return removed
        }

        /**
         * True when the user asked for an encrypted export (a password token was
         * attached) but the one-shot store no longer holds the password — e.g. the
         * process died between storing it and starting the service. Continuing
         * would silently write a PLAINTEXT archive under the .ovbk name the user
         * picked, so the export must fail instead.
         */
        internal fun passwordLostAfterToken(token: String?, password: String?): Boolean =
            !token.isNullOrBlank() && password == null

        /**
         * Starts a backup that streams the (optionally encrypted) archive
         * straight into the SAF [target] URI the user picked. No shared-storage
         * path is ever touched.
         */
        fun startBackupToUri(
            context: Context,
            containerId: String,
            displayName: String,
            password: String?,
            target: Uri
        ) {
            val intent = Intent(context, BackupRestoreService::class.java).apply {
                action = ACTION_BACKUP_TO_URI
                putExtra(EXTRA_CONTAINER_ID, containerId)
                putExtra(EXTRA_BACKUP_NAME, displayName)
                putExtra(EXTRA_TARGET_URI, target.toString())
                if (!password.isNullOrEmpty()) {
                    putExtra(EXTRA_BACKUP_PASSWORD_TOKEN, BackupPasswordStore.put(context, password))
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        @Volatile var isRunning = false

        @Volatile var currentOperation: String? = null

        // "backup" or "restore"

        /** Last overall progress (0–100) for UI reconnect when activity was backgrounded. */
        @Volatile var lastProgress: Int = 0

        @Volatile var lastMessage: String = ""

        /** Set when an operation finishes; consumed by MainActivity on resume. */
        @Volatile var lastCompleteSuccess: Boolean? = null

        @Volatile var lastCompleteMessage: String = ""

        @Volatile var lastCompleteOperation: String? = null

        /** Restored (or backed-up) container id for completion UI / launch targets. */
        @Volatile var lastCompleteContainerId: String? = null
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var activeProcess: Process? = null
    private var backupFile: File? = null

    /** SAF URI receiving the current export (for abort cleanup). */
    private var targetUri: Uri? = null

    private var rootfsDir: File? = null
    private var metadataFile: File? = null
    private var serviceThread: Thread? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Rate-limit shade updates so SystemUI (Samsung status-bar clock) stays healthy. */
    private val notifUpdater = ThrottledNotificationUpdater(
        minIntervalMs = 600L,
        maxIntervalMs = 1500L
    ) { message, progress, _ ->
        publishProgressNotificationNow(message, progress)
    }

    override fun onCreate() {
        super.onCreate()
        // FGS contract first — channel + startForeground before any WakeLock work
        // (Crash D / ForegroundServiceDidNotStartInTime on strict OEMs).
        createNotificationChannel()
        try {
            startForeground(
                NOTIF_ID,
                NotificationCompat.Builder(this, CHANNEL_BACKUP_RESTORE)
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle("OpenVM")
                    .setContentText("Preparing…")
                    .setOngoing(true)
                    .setSilent(true)
                    .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                    .build()
            )
        } catch (e: Exception) {
            Log.e(TAG, "onCreate startForeground failed", e)
        }
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG::BackupRestoreLock").apply {
                // 1 hour max
                acquire(60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock after FGS promote: ${e.message}")
        }
        // Recovery sweep for runs the system killed mid-operation: staged backup
        // tars, decrypted plaintexts and one-shot password files never die with
        // the process on their own.
        try {
            cleanupStaleOperationFiles(cacheDir)
        } catch (_: Exception) {
        }
        try {
            BackupPasswordStore.clearStale(this)
        } catch (_: Exception) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Re-assert FGS on every start before action work.
        try {
            publishProgressNotificationNow(lastMessage.ifBlank { "Working…" }, lastProgress)
        } catch (e: Exception) {
            Log.e(TAG, "onStartCommand re-promote failed", e)
        }
        when (intent?.action) {
            ACTION_ABORT -> {
                abortOperation()
            }
            ACTION_BACKUP_TO_URI -> {
                if (isRunning) {
                    notifyOperationBusy()
                } else {
                    val containerId = intent.getStringExtra(EXTRA_CONTAINER_ID) ?: ""
                    val name = intent.getStringExtra(EXTRA_BACKUP_NAME) ?: "backup"
                    val target = intent.getStringExtra(EXTRA_TARGET_URI)
                    val passwordToken = intent.getStringExtra(EXTRA_BACKUP_PASSWORD_TOKEN)
                    val password = BackupPasswordStore.take(this, passwordToken)
                    if (target.isNullOrBlank()) {
                        completeOperation(false, "Export failed: no target file was picked.")
                    } else if (passwordLostAfterToken(passwordToken, password)) {
                        completeOperation(
                            false,
                            "Export failed: the encryption password could not be recovered. " +
                                "Please start the export again."
                        )
                    } else {
                        startBackupToUri(containerId, name, password, Uri.parse(target))
                    }
                }
            }
            ACTION_START_RESTORE -> {
                if (isRunning) {
                    notifyOperationBusy()
                } else {
                    val filePath = intent.getStringExtra(EXTRA_BACKUP_FILE_PATH) ?: ""
                    val originalName = intent.getStringExtra(EXTRA_ORIGINAL_NAME)
                    val password = BackupPasswordStore.take(
                        this,
                        intent.getStringExtra(EXTRA_BACKUP_PASSWORD_TOKEN)
                    )
                    startRestore(File(filePath), originalName, password)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        notifUpdater.reset()
        wakeLock?.let { if (it.isHeld) it.release() }
        cleanupProcess()
        isRunning = false
    }

    /**
     * Durable "already running" feedback. Not a Toast (project UI policy); uses
     * its own notification id so the ongoing progress notification stays up.
     */
    private fun notifyOperationBusy() {
        val message = "An operation is already in progress."
        val notif = NotificationCompat.Builder(this, CHANNEL_BACKUP_RESTORE)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("OpenVM Backup & Restore")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(mainActivityPendingIntent())
            .build()
        try {
            val nm = NotificationManagerCompat.from(this)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                nm.areNotificationsEnabled()
            ) {
                nm.notify(NOTIF_ID_BUSY, notif)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to post busy notification", e)
        }
    }

    private fun startBackupToUri(containerId: String, name: String, password: String?, target: Uri) {
        isRunning = true
        currentOperation = "backup"
        lastProgress = 0
        lastMessage = "Preparing backup..."
        lastCompleteSuccess = null
        lastCompleteMessage = ""
        lastCompleteOperation = null
        lastCompleteContainerId = null
        targetUri = target
        notifUpdater.reset()

        publishProgressNotificationNow("Preparing export...", 0)
        LocalBroadcastManager.getInstance(this).sendBroadcast(Intent(BROADCAST_START).putExtra(EXTRA_OPERATION, "backup"))

        serviceThread = Thread {
            try {
                val containerManager = ContainerManager(this)
                val container = containerManager.getContainer(containerId)
                val rootfs = if (container != null) {
                    File(containerManager.getContainerRootfsPath(containerId))
                } else {
                    File(filesDir, "rootfs")
                }
                rootfsDir = rootfs

                val toybox = ensureToyboxInFiles()
                val toyboxFile = File(toybox)

                if (!toyboxFile.exists()) {
                    completeOperation(false, "Backup engine missing")
                    return@Thread
                }
                toyboxFile.setExecutable(true, false)

                logToMini("Starting system export of \"$name\" to the file you picked...")
                logToMini("Checking engine: ${toyboxFile.exists()} | Exe: ${toyboxFile.canExecute()}")

                val restoreEngine = ContainerRestoreEngine(this)

                // Proot/pacman leave dirs 0555 → host EACCES writing metadata (common on Arch).
                try {
                    restoreEngine.ensureHostDirAccess(rootfs, maxDepth = 8) { logToMini(it) }
                } catch (e: Exception) {
                    logToMini("! Permission fix warning: ${e.message}")
                }

                // Arch leaves gpg-agent sockets under etc/pacman.d/gnupg; toybox tar
                // cannot archive sockets and marks the run as errors. Scrub first.
                try {
                    restoreEngine.scrubUnarchivableSpecialFiles(rootfs) { logToMini(it) }
                } catch (e: Exception) {
                    logToMini("! Socket scrub warning: ${e.message}")
                }

                broadcastProgress("Analyzing container size...", 2)
                val sourceSize = getDirectorySize(rootfs)
                val targetSize = if (sourceSize > 0) sourceSize / 3 else 300 * 1024 * 1024L
                logToMini("Container size: ${sourceSize / (1024 * 1024)} MB | Expected backup size: ${targetSize / (1024 * 1024)} MB")

                // Prepare metadata
                val configJson = container?.toJson()
                val prefsName = if (containerId.isNotEmpty()) "container_${containerId}_settings" else "openvm_settings"
                val containerPrefs = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                val settingsJson = JSONObject()
                containerPrefs.all.forEach { (key, value) -> settingsJson.put(key, value) }

                val metadata = JSONObject().apply {
                    put("config", configJson)
                    put("settings", settingsJson)
                    put("version", 1)
                }
                val metadataText = metadata.toString()

                // Write metadata into rootfs (tmp is usually 1777 and always host-writable).
                val metaCandidates = listOf(
                    File(rootfs, ".openvm_config.json"),
                    File(rootfs, "tmp/.openvm_config.json"),
                    File(rootfs, "var/tmp/.openvm_config.json")
                )
                var meta: File? = null
                for (candidate in metaCandidates) {
                    try {
                        candidate.parentFile?.let { parent ->
                            parent.mkdirs()
                            try {
                                android.system.Os.chmod(parent.absolutePath, 0x1ed) // 0755
                            } catch (_: Exception) {
                                parent.setWritable(true, true)
                            }
                        }
                        try {
                            android.system.Os.chmod(rootfs.absolutePath, 0x1ed)
                        } catch (_: Exception) {
                            rootfs.setWritable(true, false)
                        }
                        candidate.writeText(metadataText)
                        if (candidate.isFile && candidate.length() > 0) {
                            meta = candidate
                            metadataFile = candidate
                            if (candidate.name != ".openvm_config.json" ||
                                candidate.parentFile != rootfs
                            ) {
                                // Also try root for clean peeks; ignore failure
                                try {
                                    File(rootfs, ".openvm_config.json").writeText(metadataText)
                                } catch (_: Exception) {
                                }
                            }
                            logToMini("✓ Metadata written (${candidate.absolutePath.removePrefix(rootfs.absolutePath)})")
                            break
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "metadata write ${candidate}: ${e.message}")
                    }
                }
                if (meta == null) {
                    logToMini("! Warning: Could not embed metadata in rootfs (restore will rely on filename hints)")
                }

                // No sidecar file: the SAF target is the single archive the user
                // picked; restore reads the .openvm_config.json embedded above.

                broadcastProgress("Compressing filesystem image...", 5)

                // Stage archive in app cache (reliable), then stream it into the SAF
                // target. Writing gzip streams directly to FUSE/sdcard has corrupted
                // Arch backups.
                val staged = File(cacheDir, "backup_stage_${System.currentTimeMillis()}.tar.gz")
                backupFile = staged // abort deletes staged if cancelled mid-run

                // Include tmp metadata path in the archive (not under --exclude tmp/* files at root of tmp...
                // We exclude the whole tmp dir — so if metadata only landed in tmp/, move it to root.
                if (meta != null && meta.absolutePath.contains("/tmp/")) {
                    try {
                        val rootMeta = File(rootfs, ".openvm_config.json")
                        meta.copyTo(rootMeta, overwrite = true)
                        meta = rootMeta
                        metadataFile = rootMeta
                        logToMini("✓ Metadata copied to rootfs root for archive")
                    } catch (e: Exception) {
                        // Exclude would drop tmp/ — write via a non-excluded path
                        try {
                            val alt = File(rootfs, "etc/openvm_config.json")
                            alt.parentFile?.mkdirs()
                            alt.writeText(metadataText)
                            meta = alt
                            logToMini("✓ Metadata placed at etc/openvm_config.json")
                        } catch (e2: Exception) {
                            logToMini("! Metadata may be missing from archive: ${e2.message}")
                        }
                    }
                }

                val pb = ProcessBuilder(
                    toybox, "tar",
                    "-C", rootfs.absolutePath,
                    "-czf", staged.absolutePath,
                    "--exclude=./tmp",
                    "--exclude=tmp",
                    "--exclude=./run",
                    "--exclude=run",
                    "--exclude=./proc",
                    "--exclude=proc",
                    "--exclude=./sys",
                    "--exclude=sys",
                    "--exclude=./dev",
                    "--exclude=dev",
                    "--exclude=./var/run",
                    "--exclude=var/run",
                    "--exclude=./etc/pacman.d/gnupg/S.*",
                    "--exclude=etc/pacman.d/gnupg/S.*",
                    "."
                ).redirectErrorStream(true)
                pb.environment()["LD_LIBRARY_PATH"] = applicationInfo.nativeLibraryDir
                pb.environment()["PATH"] = restoreEngine.prepareToyboxArchiverPath(toybox)

                val process = pb.start()
                activeProcess = process
                val logOutput = java.lang.StringBuilder()

                val monitorThread = Thread {
                    try {
                        while (isRunning && activeProcess?.isAlive == true) {
                            if (staged.exists()) {
                                val currentLength = staged.length()
                                val sizeMB = currentLength / (1024 * 1024)
                                val pct = Math.min(90, ((currentLength.toDouble() / targetSize.toDouble()) * 90.0).toInt())
                                broadcastProgress("Compressing... $sizeMB MB written", pct)
                            }
                            Thread.sleep(2000)
                        }
                    } catch (_: Exception) {
                    }
                }
                monitorThread.start()

                process.inputStream.bufferedReader().use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        logOutput.append(line).append("\n")
                    }
                }

                val exitCode = process.waitFor()
                activeProcess = null

                // Cleanup embedded metadata files
                listOf(
                    File(rootfs, ".openvm_config.json"),
                    File(rootfs, "tmp/.openvm_config.json"),
                    File(rootfs, "var/tmp/.openvm_config.json"),
                    File(rootfs, "etc/openvm_config.json")
                ).forEach { f ->
                    try {
                        if (f.exists()) f.delete()
                    } catch (_: Exception) {
                    }
                }

                val tarOk = exitCode == 0 || (exitCode == 1 && staged.exists() && staged.length() > 1024L)
                if (!tarOk) {
                    staged.delete()
                    completeOperation(false, "Backup failed (exit code $exitCode). tar output: ${logOutput.takeLast(500)}")
                    return@Thread
                }

                broadcastProgress("Verifying backup archive...", 92)
                if (!restoreEngine.verifyBackupArchive(staged, toybox)) {
                    val errTail = logOutput.takeLast(300)
                    staged.delete()
                    completeOperation(
                        false,
                        "Backup archive failed verification (corrupt or empty root). tar log: $errTail"
                    )
                    return@Thread
                }

                broadcastProgress("Writing to selected file...", 95)
                var written = 0L
                try {
                    written = streamStagedToUri(staged, target, password)
                } catch (t: Throwable) {
                    Log.e(TAG, "Export to $target failed", t)
                    // Never leave a half-written archive at the picked location —
                    // a later import would trust a corrupt or truncated export.
                    try {
                        contentResolver.delete(target, null, null)
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not remove failed export target: ${e.message}")
                    }
                    completeOperation(false, "Failed to save the export: ${t.message}")
                    return@Thread
                } finally {
                    staged.delete()
                }

                val sizeMB = written / 1024 / 1024
                val status = if (exitCode == 0) "successful" else "completed with warnings"
                val locked = if (!password.isNullOrEmpty()) " (password-encrypted)" else " (not encrypted)"
                completeOperation(
                    true,
                    "Export $status$locked — $sizeMB MB saved to the file you picked",
                    containerId = containerId
                )
            } catch (t: Throwable) {
                Log.e(TAG, "Backup exception", t)
                completeOperation(false, "Backup failed: ${t.message}")
            }
        }
        serviceThread?.start()
    }

    /**
     * Streams the staged tarball into the SAF [target], encrypting with
     * [password] when set. Prefers a writable [ParcelFileDescriptor] so the
     * bytes can be fsynced before success is reported; falls back to
     * [contentResolver] OutputStream for providers without file descriptors.
     *
     * @return the number of bytes written to the target
     */
    private fun streamStagedToUri(staged: File, target: Uri, password: String?): Long {
        var pfd: ParcelFileDescriptor? = null
        var raw: OutputStream? = null
        try {
            pfd = try {
                contentResolver.openFileDescriptor(target, "wt")
            } catch (e: Exception) {
                Log.w(TAG, "openFileDescriptor(wt) failed for $target: ${e.message}")
                null
            }
            raw = if (pfd != null) {
                FileOutputStream(pfd.fileDescriptor)
            } else {
                contentResolver.openOutputStream(target)
                    ?: throw Exception("Cannot open the selected file for writing")
            }
            val counting = CountingOutputStream(raw)
            val total = staged.length().coerceAtLeast(1L)
            if (password.isNullOrEmpty()) {
                staged.inputStream().use { input ->
                    val buffer = ByteArray(EXPORT_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        counting.write(buffer, 0, read)
                        reportWriteProgress(counting.count, total)
                    }
                }
            } else {
                logToMini("Encrypting the export with your password…")
                // Post-quantum authenticity footer (ML-DSA-65, NIST FIPS 204):
                // the whole encrypted stream is signed with the device keyring
                // so any OpenVM install can later verify the backup's origin.
                // Unavailable PQ engine -> v2 backup, identical to before.
                val pqSigner = try {
                    val keyring = com.openvm.pq.PQKeyring.forDir(
                        com.openvm.pq.PQKeyring.defaultDir(filesDir)
                    )
                    BackupCrypto.PqBackupSigner { digest ->
                        val (publicKey, signature) = keyring.dsaSign(digest)
                        BackupCrypto.PqBackupSignature(publicKey, signature)
                    }.also { logToMini("Signing the export with ML-DSA-65 (NIST FIPS 204)…") }
                } catch (e: Exception) {
                    Log.w(TAG, "PQ backup signing unavailable: ${e.message}")
                    null
                }
                staged.inputStream().use { input ->
                    BackupCrypto.encrypt(input, counting, password, pqSigner)
                }
            }
            counting.flush()
            raw.flush()
            // Best-effort fsync so the provider commits bytes before success.
            try {
                (raw as? FileOutputStream)?.fd?.sync()
            } catch (e: Exception) {
                Log.w(TAG, "Export fsync skipped: ${e.message}")
            }
            val written = counting.count
            if (written <= 0L) {
                throw Exception("Nothing was written to the file")
            }
            if (password.isNullOrEmpty() && written != staged.length()) {
                throw Exception("Copy size mismatch ($written of ${staged.length()} bytes)")
            }
            if (!password.isNullOrEmpty() && written < staged.length()) {
                throw Exception("Encrypted export is incomplete")
            }
            return written
        } finally {
            try {
                raw?.close()
            } catch (_: Exception) {
            }
            try {
                pfd?.close()
            } catch (_: Exception) {
            }
        }
    }

    /** Maps bytes written onto the 95–99 band of the backup progress bar. */
    private fun reportWriteProgress(written: Long, total: Long) {
        val band = (95 + ((written * 4L) / total).toInt().coerceAtMost(4)).coerceIn(95, 99)
        if (band != lastProgress) {
            broadcastProgress("Writing... ${written / (1024L * 1024L)} MB", band)
        }
    }

    /** Counts bytes so the export can verify and report the written size. */
    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var count = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            count += len
        }

        override fun flush() {
            delegate.flush()
        }

        override fun close() {
            delegate.close()
        }
    }

    private fun startRestore(file: File, originalName: String?, password: String? = null) {
        isRunning = true
        currentOperation = "restore"
        lastProgress = 0
        lastMessage = "Preparing restore..."
        lastCompleteSuccess = null
        lastCompleteMessage = ""
        lastCompleteOperation = null
        lastCompleteContainerId = null
        notifUpdater.reset()

        publishProgressNotificationNow("Preparing restore...", 0)
        LocalBroadcastManager.getInstance(this).sendBroadcast(Intent(BROADCAST_START).putExtra(EXTRA_OPERATION, "restore"))

        serviceThread = Thread {
            var createdContainerId: String? = null
            try {
                val containerManager = ContainerManager(this)
                val engine = ContainerRestoreEngine(this)

                val archive = try {
                    BackupArchiveIo.prepareArchiveForRestore(
                        file = file,
                        password = password,
                        cacheDir = cacheDir,
                        onLog = { logToMini(it) },
                        onPqSignature = { info ->
                            if (info.verified) {
                                logToMini("✓ Backup signature verified (ML-DSA-65, NIST FIPS 204)")
                            } else {
                                logToMini("ℹ Backup has no post-quantum signature (legacy format)")
                            }
                        }
                    )
                } catch (e: BackupCrypto.PQTamperedBackupException) {
                    deleteRestoreSourceCopy(file)
                    completeOperation(false, "${e.message}")
                    return@Thread
                } catch (e: BackupCrypto.WrongPasswordException) {
                    deleteRestoreSourceCopy(file)
                    completeOperation(false, "This backup is password-protected. Enter the password to restore.")
                    return@Thread
                } catch (e: Exception) {
                    deleteRestoreSourceCopy(file)
                    completeOperation(false, "Could not open backup: ${e.message}")
                    return@Thread
                }

                val rawName = (originalName ?: file.name)
                    .replace(BackupCrypto.FILE_SUFFIX, "")
                    .replace(BackupCrypto.LEGACY_FILE_SUFFIX, "")
                    .replace(".tar.gz", "")
                    .replace(".tar.xz", "")
                    .replace(".tgz", "")
                    .replace(".tar", "")
                    .replace("restore_temp", "")
                    .replace("Restore", "", ignoreCase = true)
                    .replace("_", " ")
                    .replace("-", " ")
                    .trim()

                // Prefer sidecar / embedded metadata (correct distro) over filename.
                val peekMeta = try {
                    val sidecarText = BackupArchiveIo.readSidecarText(file)
                    val fromSidecar = if (!sidecarText.isNullOrBlank()) {
                        try {
                            JSONObject(sidecarText).also {
                                logToMini("✓ Read sidecar metadata: ${BackupArchiveIo.expectedSidecarFile(file).name}")
                            }
                        } catch (_: Throwable) {
                            null
                        }
                    } else {
                        null
                    }
                    fromSidecar ?: engine.peekBackupMetadata(archive)
                } catch (e: Exception) {
                    Log.w(TAG, "peek metadata: ${e.message}")
                    null
                }
                val peekConfig = peekMeta?.optJSONObject("config")
                val metaDistro = peekConfig?.optString("distro", "")?.takeIf { it.isNotBlank() }
                val metaDe = peekConfig?.optString("de", "")?.takeIf { it.isNotBlank() }
                val metaWm = peekConfig?.optString("wm", "")?.takeIf { it.isNotBlank() }
                val metaUser = peekConfig?.optString("username", "")?.takeIf {
                    it.isNotBlank() && !it.equals("root", ignoreCase = true)
                }
                val metaName = peekConfig?.optString("name", "")?.takeIf { it.isNotBlank() }
                val metaGui = peekConfig?.optString("guiMode", "")?.takeIf { it.isNotBlank() }
                val metaUserType = peekConfig?.optString("userType", "")
                    ?.takeIf { ContainerConfig.isKnownUserType(it) }

                val distro = metaDistro
                    ?: engine.detectDistroFromName(rawName)
                    ?: engine.detectDistroFromName(originalName ?: file.name)
                    ?: "alpine"

                val displayName = when {
                    !metaName.isNullOrBlank() -> "Restored: $metaName"
                    rawName.isEmpty() || rawName.equals("temp", ignoreCase = true) -> "Restored Backup"
                    rawName.contains("alpine", ignoreCase = true) -> "Restored: Alpine"
                    rawName.contains("kali", ignoreCase = true) -> "Restored: Kali Linux"
                    rawName.contains("debian", ignoreCase = true) -> "Restored: Debian"
                    rawName.contains("ubuntu", ignoreCase = true) -> "Restored: Ubuntu"
                    rawName.contains("arch", ignoreCase = true) -> "Restored: Arch Linux"
                    distro == "kali" -> "Restored: Kali Linux"
                    distro == "archlinux" -> "Restored: Arch Linux"
                    else -> rawName.split(" ").filter { it.isNotEmpty() }
                        .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
                }

                if (peekMeta != null) {
                    logToMini("✓ Read backup metadata (distro=$distro)")
                } else {
                    logToMini("ℹ No embedded metadata; using distro hint: $distro")
                }

                // Placeholder username; after extract we sync from metadata + /home + passwd.
                val config = containerManager.createNewContainer(
                    distro = distro,
                    de = metaDe ?: "xfce4",
                    wm = metaWm ?: "none",
                    software = emptyList(),
                    username = metaUser ?: "OpenVM",
                    customName = displayName,
                    guiMode = metaGui ?: "x11",
                    userType = metaUserType ?: ContainerConfig.USER_TYPE_SUDO
                )
                if (!containerManager.addContainer(config)) {
                    completeOperation(false, "Cannot restore: maximum number of containers reached.")
                    return@Thread
                }
                createdContainerId = config.id
                val containerId = config.id
                val rootfs = File(containerManager.getContainerRootfsPath(containerId))
                rootfsDir = rootfs

                logToMini("Starting full system restore from ${file.absolutePath}...")
                logToMini("Backup file size: ${archive.length() / (1024 * 1024)} MB (target distro: $distro)")

                killStaleVncProcess()

                // Same engine used by golden-image install (toybox symlink + tar extract)
                var extractError: String? = null
                try {
                    engine.extractBackupIntoRootfs(
                        archive = archive,
                        rootfsDir = rootfs,
                        onProgress = { fraction, message ->
                            val pct = (5 + (fraction * 90f)).toInt().coerceIn(5, 95)
                            broadcastProgress(message, pct)
                        },
                        isCancelled = { !isRunning },
                        scanMemberPaths = true
                    )
                } catch (e: Exception) {
                    extractError = e.message
                    Log.e(TAG, "Restore extract failed", e)
                } finally {
                    // The decrypted plaintext and the picker's cache copy can be
                    // GB-sized — drop them as soon as extraction ran (either way)
                    // instead of leaving them in cacheDir forever.
                    deleteRestoreSourceCopy(file)
                    if (archive.absolutePath != file.absolutePath) {
                        try {
                            archive.delete()
                        } catch (_: Exception) {
                        }
                    }
                }

                val isSuccess = if (extractError == null) {
                    engine.validateAndFix(rootfs, containerId, containerManager) { logToMini(it) }
                } else {
                    logToMini("! $extractError")
                    false
                }

                if (isSuccess) {
                    // Metadata first, then force username from real rootfs user
                    engine.applyEmbeddedMetadata(rootfs, containerId, containerManager) { logToMini(it) }
                    val restoredUser = engine.syncContainerUsername(
                        rootfs, containerId, containerManager,
                        onLog = { logToMini(it) }
                    )
                    logToMini("✓ Restored session user: $restoredUser")
                    try {
                        engine.installProotHelpers(rootfs) { logToMini(it) }
                    } catch (e: Exception) {
                        logToMini("! Proot helpers: ${e.message}")
                    }
                    // Arch again after helpers (xkb / pacman SigLevel)
                    try {
                        engine.prepareArchAfterRestore(rootfs) { logToMini(it) }
                    } catch (e: Exception) {
                        logToMini("! Arch post-restore: ${e.message}")
                    }
                    // Force identity files even if installProotHelpers ran first with a
                    // placeholder — this is what makes whoami/PS1 show the backup user.
                    engine.applySessionIdentity(rootfs, restoredUser, onLog = { logToMini(it) })

                    // Mark container installed and rewrite launch scripts as restored user
                    val container = containerManager.getContainer(containerId)
                    if (container != null) {
                        if (!container.isInstalled) {
                            containerManager.updateContainer(container.copy(isInstalled = true))
                        }
                        val ready = containerManager.getContainer(containerId) ?: container
                        val bootstrap = Bootstrap(this)
                        bootstrap.applyContainerPreset(ready.copy(username = restoredUser))
                        bootstrap.setupDisplayConfig(rootfs)
                    }

                    // Keep the container (do not clean up); still report its id for the
                    // completion dialog so Launch Desktop/Terminal targets this card.
                    val finishedId = containerId
                    createdContainerId = null
                    completeOperation(
                        true,
                        "Restore complete — system ready (user: $restoredUser)",
                        containerId = finishedId
                    )
                } else {
                    // Drop the half-created container so a failed Arch restore
                    // does not leave a broken Alpine-labelled card behind.
                    try {
                        createdContainerId?.let { containerManager.removeContainer(it) }
                    } catch (e: Exception) {
                        Log.w(TAG, "cleanup failed container: ${e.message}")
                    }
                    createdContainerId = null
                    completeOperation(false, "Restore failed: ${extractError ?: "validation failed"}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Restore exception", e)
                try {
                    createdContainerId?.let { ContainerManager(this).removeContainer(it) }
                } catch (_: Exception) {
                }
                completeOperation(false, "Restore failed: ${e.message}")
            } catch (t: Throwable) {
                Log.e(TAG, "Restore fatal", t)
                try {
                    createdContainerId?.let { ContainerManager(this).removeContainer(it) }
                } catch (_: Exception) {
                }
                completeOperation(false, "Restore failed: ${t.javaClass.simpleName}")
            }
        }
        serviceThread?.start()
    }

    /** Remove the picker's cache copy of the archive (never a user-owned file). */
    private fun deleteRestoreSourceCopy(picked: File) {
        try {
            if (picked.parentFile?.absolutePath == cacheDir.absolutePath) {
                picked.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun abortOperation() {
        if (!isRunning) return
        logToMini("! Operation aborted by user")
        cleanupProcess()

        if (currentOperation == "backup") {
            try {
                backupFile?.let {
                    if (it.exists()) {
                        it.delete()
                        Log.d(TAG, "Deleted aborted backup file: ${it.absolutePath}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete aborted backup file", e)
            }
            // Best-effort removal of the half-written SAF export target.
            targetUri?.let { uri ->
                try {
                    contentResolver.delete(uri, null, null)
                    Log.d(TAG, "Deleted aborted export target: $uri")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not delete aborted export target: ${e.message}")
                }
            }
        }
        targetUri = null

        completeOperation(false, "${currentOperation?.replaceFirstChar { it.uppercase() }} aborted")
    }

    private fun cleanupProcess() {
        try {
            activeProcess?.destroy()
        } catch (e: Exception) {}
        activeProcess = null

        try {
            metadataFile?.let {
                if (it.exists()) it.delete()
            }
        } catch (e: Exception) {}
        metadataFile = null
    }

    private fun completeOperation(
        success: Boolean,
        message: String,
        containerId: String? = null
    ) {
        isRunning = false
        val op = currentOperation ?: "backup"

        logToMini(if (success) "✓ $message" else "! $message")

        // Snapshot for UI reconnect if COMPLETE broadcast is missed while paused.
        lastProgress = if (success) 100 else lastProgress
        lastMessage = message
        lastCompleteSuccess = success
        lastCompleteMessage = message
        lastCompleteOperation = op
        lastCompleteContainerId = if (success) containerId else null

        val intent = Intent(BROADCAST_COMPLETE).apply {
            putExtra(EXTRA_OPERATION, op)
            putExtra(EXTRA_SUCCESS, success)
            putExtra(EXTRA_MESSAGE, message)
            if (containerId != null) putExtra(EXTRA_CONTAINER_ID, containerId)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)

        if (success) {
            // Auto-dismiss progress notification (same behavior as container install).
            dismissProgressNotification(
                finalMessage = if (op == "backup") "Backup complete" else "Restore complete",
                finalProgress = 100
            )
        } else {
            // Keep a failure notification the user can read/dismiss; drop the ongoing FGS.
            val finalTitle = if (op == "backup") "Backup failed" else "Restore failed"
            notifUpdater.cancelPending()
            try {
                postFailureNotification(finalTitle, message)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to post failure notification", e)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(true)
                }
            } catch (_: Exception) {
            }
            // Failure uses NOTIF_ID via notify after remove — re-post so it stays.
            try {
                postFailureNotification(finalTitle, message)
            } catch (_: Exception) {
            }
        }
        stopSelf()
    }

    private fun broadcastProgress(message: String, progress: Int = 0) {
        // Extract's size-walk monitor can finish after completeOperation.
        // Do not reopen the Settings bar or wipe the completion snapshot.
        if (!isRunning) return
        val pct = progress.coerceIn(0, 100)
        // Monotonic so out-of-order monitor ticks never reverse the bar.
        val effective = if (lastProgress in 0..100) maxOf(lastProgress, pct) else pct
        lastProgress = effective
        lastMessage = message

        val op = currentOperation ?: "backup"
        val intent = Intent(BROADCAST_PROGRESS).apply {
            putExtra(EXTRA_OPERATION, op)
            // Same overall % the notification bar uses.
            putExtra(EXTRA_MESSAGE, "$message|$effective")
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
        // Throttled — in-app banner still gets every broadcast above.
        notifUpdater.update(
            message = message,
            progress = effective,
            deterministic = true,
            force = effective >= 100 || effective == 0
        )
    }

    private fun getDirectorySize(dir: File): Long {
        var size = 0L
        val stack = java.util.Stack<File>()
        stack.push(dir)
        val rootPath = dir.absolutePath
        while (stack.isNotEmpty()) {
            val current = stack.pop()
            if (java.nio.file.Files.isSymbolicLink(current.toPath())) {
                continue
            }

            // Check relative path to exclude matched directories
            val relPath = current.absolutePath.substringAfter(rootPath).trimStart('/')
            if (relPath.startsWith("tmp") ||
                relPath.startsWith("run") ||
                relPath.startsWith("proc") ||
                relPath.startsWith("sys") ||
                relPath.startsWith("dev") ||
                relPath.startsWith("var/run")) {
                continue
            }

            val files = current.listFiles()
            if (files != null) {
                for (f in files) {
                    if (java.nio.file.Files.isSymbolicLink(f.toPath())) {
                        continue
                    }
                    val fRelPath = f.absolutePath.substringAfter(rootPath).trimStart('/')
                    if (fRelPath.startsWith("tmp") ||
                        fRelPath.startsWith("run") ||
                        fRelPath.startsWith("proc") ||
                        fRelPath.startsWith("sys") ||
                        fRelPath.startsWith("dev") ||
                        fRelPath.startsWith("var/run")) {
                        continue
                    }
                    if (f.isDirectory) {
                        stack.push(f)
                    } else {
                        size += f.length()
                    }
                }
            }
        }
        return size
    }

    private fun logToMini(message: String) {
        val intent = Intent(SetupForegroundService.BROADCAST_LOG_LINE).apply {
            putExtra(SetupForegroundService.EXTRA_MESSAGE, message)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    private fun killStaleVncProcess() {
        try {
            // Find and kill running Xvnc or vnc processes
            val pb = ProcessBuilder("pkill", "-f", "Xvnc")
            pb.start().waitFor()
        } catch (e: Exception) {}
    }

    /** Backup still needs toybox path for tar -c. */
    private fun ensureToyboxInFiles(): String {
        return ContainerRestoreEngine(this).ensureToyboxPath()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_BACKUP_RESTORE,
                "Linux System Backup & Restore",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows progress of container backup or restore"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun mainActivityPendingIntent(): PendingIntent {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getActivity(this, 0, openIntent, flags)
    }

    private fun buildProgressNotification(message: String, progress: Int = 0): Notification {
        val abortIntent = Intent(this, BackupRestoreService::class.java).apply {
            action = ACTION_ABORT
        }
        val abortPendingIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.getService(this, 101, abortIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        } else {
            PendingIntent.getService(this, 101, abortIntent, PendingIntent.FLAG_UPDATE_CURRENT)
        }

        return NotificationCompat.Builder(this, CHANNEL_BACKUP_RESTORE)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (currentOperation == "backup") "OpenVM Export" else "OpenVM Restore")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(mainActivityPendingIntent())
            .setProgress(100, progress.coerceIn(0, 100), false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Abort",
                abortPendingIntent
            )
            .build()
    }

    /** Immediate SystemUI publish — only from throttler or FGS start. */
    private fun publishProgressNotificationNow(message: String, progress: Int = 0) {
        val notif = buildProgressNotification(message, progress)
        try {
            startForeground(NOTIF_ID, notif)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update progress notification via startForeground", e)
            try {
                val nm = NotificationManagerCompat.from(this)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    nm.areNotificationsEnabled()
                ) {
                    nm.notify(NOTIF_ID, notif)
                }
            } catch (e2: Exception) {
                Log.e(TAG, "Failed to update notification", e2)
            }
        }
    }

    private fun dismissProgressNotification(finalMessage: String, finalProgress: Int) {
        notifUpdater.cancelPending()
        try {
            publishProgressNotificationNow(finalMessage, finalProgress)
        } catch (_: Exception) {
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (e: Exception) {
            Log.w(TAG, "stopForeground remove: ${e.message}")
        }
        mainHandler.post {
            try {
                getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
            } catch (_: Exception) {
            }
        }
        mainHandler.postDelayed({
            try {
                getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
            } catch (_: Exception) {
            }
        }, 800L)
    }

    /** Non-ongoing failure notice the user can swipe away. */
    private fun postFailureNotification(title: String, message: String) {
        val notif = NotificationCompat.Builder(this, CHANNEL_BACKUP_RESTORE)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(mainActivityPendingIntent())
            .build()
        try {
            val nm = NotificationManagerCompat.from(this)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                nm.areNotificationsEnabled()
            ) {
                nm.notify(NOTIF_ID, notif)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to post failure notification", e)
        }
    }
}
