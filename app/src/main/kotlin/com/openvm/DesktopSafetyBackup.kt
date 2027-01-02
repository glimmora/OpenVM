package com.openvm

import android.content.Context
import java.io.File

/**
 * Safety backups for the kebab "Desktop" sheet (v1.13.0).
 *
 * Changing, installing or removing a desktop environment is the most invasive
 * one-tap operation in the app, so the sheet offers a pre-flight .ovbk
 * snapshot. Snapshots stream through the normal [BackupRestoreService] export
 * pipeline (same compression, same foreground-service progress UI) into the
 * app's private storage — no SAF picker, no permissions.
 *
 * Only the newest [KEEP_PER_CONTAINER] snapshot per container is kept; older
 * ones are pruned after each new snapshot so private storage cannot grow
 * without bound. Snapshots are unencrypted (the container's own data is not
 * secret to the app that owns it) and can be restored as a NEW environment
 * from the Desktop sheet or deleted from there.
 */
object DesktopSafetyBackup {

    /** Snapshots retained per container (newest kept, older pruned). */
    const val KEEP_PER_CONTAINER = 1

    /** Private dir holding the snapshots: filesDir/desktop-backups/. */
    fun backupDir(context: Context): File =
        File(context.filesDir, "desktop-backups").apply { mkdirs() }

    /** Fresh snapshot target for one desktop change. */
    fun nextTargetFile(context: Context, containerId: String): File =
        File(backupDir(context), "$containerId-${System.currentTimeMillis()}.ovbk")

    /** All snapshots for [containerId], newest first; empty when none. */
    fun snapshotsFor(context: Context, containerId: String): List<File> =
        snapshotsIn(backupDir(context), containerId)

    /** Pure variant of [snapshotsFor] for an explicit directory (tests). */
    fun snapshotsIn(dir: File, containerId: String): List<File> =
        dir.listFiles { f ->
            f.isFile && f.name.startsWith("$containerId-") && f.name.endsWith(".ovbk")
        }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    /** Newest snapshot for [containerId], or null when there is none. */
    fun latestSnapshot(context: Context, containerId: String): File? =
        snapshotsFor(context, containerId).firstOrNull()

    /**
     * Delete every snapshot for [containerId] except the newest
     * [KEEP_PER_CONTAINER]. Best-effort — a failed delete never throws.
     */
    fun pruneOldSnapshots(context: Context, containerId: String) {
        pruneOldSnapshotsIn(backupDir(context), containerId)
    }

    /** Pure variant of [pruneOldSnapshots] for an explicit directory (tests). */
    fun pruneOldSnapshotsIn(dir: File, containerId: String) {
        val all = snapshotsIn(dir, containerId)
        if (all.size <= KEEP_PER_CONTAINER) return
        all.drop(KEEP_PER_CONTAINER).forEach { f ->
            try {
                if (!f.delete()) {
                    android.util.Log.w("DesktopSafetyBackup", "could not delete ${f.name}")
                }
            } catch (_: Exception) {
                // best effort only
            }
        }
    }

    /** Total bytes used by all snapshots (all containers). */
    fun totalBytes(context: Context): Long =
        backupDir(context).listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    /** Human label for [bytes] — shared with the Diagnostics storage card. */
    fun formatBytes(bytes: Long): String = StorageHousekeeping.formatBytes(bytes)
}
