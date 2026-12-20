package com.openvm

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AlertDialog
import java.io.File
import java.io.FileOutputStream

/**
 * Backup / restore UX coordinator. All file access goes through SAF
 * (Storage Access Framework) — the app never touches /sdcard directly.
 */
class BackupRestoreController(
    private val activity: Activity,
    private val containerManager: ContainerManager,
    private val containerAdapterProvider: () -> ContainerCardController?,
    private val pickBackupLauncher: ActivityResultLauncher<Array<String>>,
    private val exportBackupLauncher: ActivityResultLauncher<String>,
    private val onLogToMini: (String) -> Unit,
    private val onSetupCompleteCall: () -> Unit
) {

    companion object {
        /** SAF picker accepts .ovbk / .plbk / .tar.gz / .tar backup files. */
        private val RESTORE_PICK_TYPES = arrayOf(
            "application/octet-stream",
            "application/gzip",
            "application/x-gzip",
            "application/x-tar",
            "application/tar",
            "application/x-compressed-tar"
        )
    }

    /** Container + password the user confirmed; the SAF target comes next. */
    private data class PendingExport(
        val containerId: String,
        val displayName: String,
        val password: String?
    )

    private var pendingExport: PendingExport? = null

    fun confirmBackup() {
        val installedContainers = containerManager.getContainers().filter { it.isInstalled }

        if (installedContainers.isEmpty()) {
            if (!activity.isFinishing && !activity.isDestroyed) {
                AlertDialog.Builder(activity)
                    .setTitle("Export")
                    .setMessage("No installed containers to backup")
                    .setPositiveButton("OK", null)
                    .show()
            }
            return
        }

        if (installedContainers.size == 1) {
            showExportDialog(installedContainers[0])
            return
        }

        // Show selection dialog
        val names = installedContainers.map { it.name }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("Select Container to Export")
            .setItems(names) { _, which ->
                showExportDialog(installedContainers[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Export flow: optional password, then the SAF CreateDocument picker
     * (suggested name "OpenVM_<container>.ovbk"). The chosen target is
     * streamed by [BackupRestoreService] — no shared-storage paths involved.
     */
    fun showExportDialog(container: ContainerConfig) {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()

        val passwordInput = EditText(activity).apply {
            hint = "Password (recommended)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val warning = TextView(activity).apply {
            text = "You will choose where to save the file. Without a password this is a plain " +
                "archive. It can contain SSH keys, browser profiles, Git credentials, and shell history."
            textSize = 13f
        }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(warning)
            addView(passwordInput, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = pad })
        }

        AlertDialog.Builder(activity)
            .setTitle("Export: ${container.name}")
            .setView(layout)
            .setPositiveButton("Export") { _, _ ->
                val password = passwordInput.text.toString()
                if (password.isEmpty()) {
                    confirmUnencryptedExport(container.id, container.name)
                } else {
                    beginExport(container.id, container.name, password)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmUnencryptedExport(containerId: String, displayName: String) {
        AlertDialog.Builder(activity)
            .setTitle("Save without encryption?")
            .setMessage(
                "This archive is not encrypted. Anyone who can open the file can read it, " +
                    "including SSH keys and browser data inside the distro."
            )
            .setPositiveButton("Export anyway") { _, _ ->
                beginExport(containerId, displayName, null)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Stores the pending export and opens the SAF save picker. The SAF result
     * lands in [onExportTargetSelected] which hands the target to the service.
     */
    fun beginExport(containerId: String, displayName: String, password: String? = null) {
        val container = containerManager.getContainer(containerId)
        if (container == null) {
            if (!activity.isFinishing && !activity.isDestroyed) {
                AlertDialog.Builder(activity)
                    .setTitle("Export")
                    .setMessage("Environment not found")
                    .setPositiveButton("OK", null)
                    .show()
            }
            return
        }
        pendingExport = PendingExport(containerId, displayName, password)
        exportBackupLauncher.launch(suggestedExportFileName(container.name))
    }

    /** SAF CreateDocument result — starts the streaming backup to the picked URI. */
    fun onExportTargetSelected(uri: Uri) {
        val pending = pendingExport ?: return
        pendingExport = null
        BackupRestoreService.startBackupToUri(
            context = activity,
            containerId = pending.containerId,
            displayName = pending.displayName,
            password = pending.password,
            target = uri
        )
    }

    /** Legacy bridge used by MainActivity — now routes into the SAF export flow. */
    fun performBackup(containerId: String, name: String, password: String? = null) {
        beginExport(containerId, name, password)
    }

    fun confirmRestore() {
        // SAF import: go straight to the document picker (.ovbk / .plbk / .tar.gz).
        // Restore always creates a new container — never wipes existing ones.
        pickBackupLauncher.launch(RESTORE_PICK_TYPES)
    }

    fun restoreAskingPasswordIfNeeded(backupFile: File, originalName: String? = null) {
        if (BackupCrypto.isEncryptedName(backupFile.name) || BackupCrypto.isEncryptedFile(backupFile)) {
            promptBackupPassword { password ->
                performRestore(backupFile, originalName, password)
            }
        } else {
            performRestore(backupFile, originalName, null)
        }
    }

    private fun promptBackupPassword(onPassword: (String) -> Unit) {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val input = EditText(activity).apply {
            hint = "Backup password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(activity)
            .setTitle("Encrypted backup")
            .setMessage("This archive is password-protected.")
            .setView(layout)
            .setPositiveButton("Restore") { _, _ ->
                onPassword(input.text.toString())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun performRestore(backupFile: File, originalName: String? = null, password: String? = null) {
        val intent = Intent(activity, BackupRestoreService::class.java).apply {
            action = BackupRestoreService.ACTION_START_RESTORE
            putExtra(BackupRestoreService.EXTRA_BACKUP_FILE_PATH, backupFile.absolutePath)
            if (originalName != null) {
                putExtra(BackupRestoreService.EXTRA_ORIGINAL_NAME, originalName)
            }
            if (!password.isNullOrEmpty()) {
                putExtra(
                    BackupRestoreService.EXTRA_BACKUP_PASSWORD_TOKEN,
                    BackupPasswordStore.put(activity, password)
                )
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            activity.startForegroundService(intent)
        } else {
            activity.startService(intent)
        }
    }

    fun validateAndFixRestoredSystem(rootfs: File, containerId: String): Boolean {
        onLogToMini("Validating restored system...")

        // Delegate to the shared engine so Arch (usrmerge, pacman, xkb) matches Settings restore.
        val engine = ContainerRestoreEngine(activity)
        return engine.validateAndFix(rootfs, containerId, containerManager) { onLogToMini(it) }
    }

    fun performRestoreFromUri(uri: Uri) {
        val originalName = getFileNameFromUri(uri)
        val tempFile = File(activity.cacheDir, "restore_temp.tar.gz")
        onLogToMini("Copying backup ${originalName ?: ""} from storage...")

        Thread {
            try {
                activity.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output)
                    }
                }
                activity.runOnUiThread { restoreAskingPasswordIfNeeded(tempFile, originalName) }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        AlertDialog.Builder(activity)
                            .setTitle("Restore")
                            .setMessage("Failed to load backup: ${e.message}")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            }
        }.start()
    }

    fun getFileNameFromUri(uri: Uri): String? {
        var name: String? = null
        try {
            activity.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex != -1) {
                        name = cursor.getString(nameIndex)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("BackupRestoreController", "Failed to get filename from URI: ${e.message}")
        }
        return name
    }

    private fun suggestedExportFileName(containerName: String): String {
        // "OpenVM <container name>.ovbk" with spaces (and unsafe characters) sanitized.
        val clean = containerName.trim()
            .replace(Regex("[^A-Za-z0-9._()-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '.')
            .ifEmpty { "environment" }
        return "OpenVM_$clean.ovbk"
    }
}
