package com.openvm.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import com.openvm.BackupArchiveIo
import com.openvm.BackupCrypto
import com.openvm.BackupPasswordStore
import com.openvm.BackupRestoreService
import com.openvm.ContainerManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Backup / import hub entry (contract for the container settings sheet, I-04).
 *
 * `BackupExportEntry(containerId, onDone)` renders the menu rows that export the
 * container's environment to a file the user picks via SAF (no
 * MANAGE_EXTERNAL_STORAGE needed), keep the legacy /sdcard/OpenVM Backup quick
 * export as a second option when all-files access is granted, and offer a SAF
 * import. Work runs inside [BackupRestoreService] (foreground); this composable
 * only drives launchers, progress and the result snackbar.
 */
@Composable
fun BackupExportEntry(containerId: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val containerManager = remember { ContainerManager(context.applicationContext) }
    val container = remember(containerId) { containerManager.getContainer(containerId) }
    val containerName = container?.name ?: "container"
    val safeName = remember(containerName) {
        BackupArchiveIo.sanitizeBackupName(containerName) ?: "container"
    }

    // Flow state
    var awaitingResult by remember { mutableStateOf(false) }
    var progressVisible by remember { mutableStateOf(false) }
    var progressPct by remember { mutableIntStateOf(0) }
    var progressMsg by remember { mutableStateOf("") }
    var showPasswordDialog by remember { mutableStateOf(false) }
    var pendingPassword by remember { mutableStateOf<String?>(null) } // chosen; waiting for SAF file
    var showImportPasswordDialog by remember { mutableStateOf(false) }
    var pendingImportFile by remember { mutableStateOf<File?>(null) }
    var pendingImportName by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun defaultExportName(password: String?): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val ext = if (password != null) BackupCrypto.FILE_SUFFIX else ".tar.gz"
        return "openvm-$safeName-$stamp$ext"
    }

    fun startExport(uri: Uri, password: String?) {
        val intent = Intent(context, BackupRestoreService::class.java).apply {
            action = BackupRestoreService.ACTION_START_EXPORT
            putExtra(BackupRestoreService.EXTRA_CONTAINER_ID, containerId)
            putExtra(BackupRestoreService.EXTRA_EXPORT_URI, uri.toString())
            if (!password.isNullOrEmpty()) {
                putExtra(
                    BackupRestoreService.EXTRA_BACKUP_PASSWORD_TOKEN,
                    BackupPasswordStore.put(context, password)
                )
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
        awaitingResult = true
        progressVisible = true
        progressPct = 0
        progressMsg = "Preparing export…"
    }

    fun startQuickExport(password: String?) {
        val name = defaultExportName(password)
            .removeSuffix(if (password != null) BackupCrypto.FILE_SUFFIX else ".tar.gz")
            .let { BackupArchiveIo.sanitizeBackupName(it) ?: "openvm-$safeName" }
        val intent = Intent(context, BackupRestoreService::class.java).apply {
            action = BackupRestoreService.ACTION_START_BACKUP
            putExtra(BackupRestoreService.EXTRA_CONTAINER_ID, containerId)
            putExtra(BackupRestoreService.EXTRA_BACKUP_NAME, name)
            if (!password.isNullOrEmpty()) {
                putExtra(
                    BackupRestoreService.EXTRA_BACKUP_PASSWORD_TOKEN,
                    BackupPasswordStore.put(context, password)
                )
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
        awaitingResult = true
        progressVisible = true
        progressPct = 0
        progressMsg = "Preparing backup…"
    }

    fun startRestore(tempFile: File, originalName: String?, password: String?) {
        val intent = Intent(context, BackupRestoreService::class.java).apply {
            action = BackupRestoreService.ACTION_START_RESTORE
            putExtra(BackupRestoreService.EXTRA_BACKUP_FILE_PATH, tempFile.absolutePath)
            if (!originalName.isNullOrBlank()) {
                putExtra(BackupRestoreService.EXTRA_ORIGINAL_NAME, originalName)
            }
            if (!password.isNullOrEmpty()) {
                putExtra(
                    BackupRestoreService.EXTRA_BACKUP_PASSWORD_TOKEN,
                    BackupPasswordStore.put(context, password)
                )
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
        awaitingResult = true
        progressVisible = true
        progressPct = 0
        progressMsg = "Preparing restore…"
    }

    // SAF file creation — default name depends on the (already chosen) password.
    val createFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val password = pendingPassword
        pendingPassword = null
        if (uri == null) {
            // User cancelled the picker; nothing was started.
            return@rememberLauncherForActivityResult
        }
        startExport(uri, password)
    }

    // SAF import (OpenDocument). The restore service needs a plain path, so the
    // picked document is copied into the app cache first (unique temp name).
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        awaitingResult = true
        progressVisible = true
        progressMsg = "Copying backup from storage…"
        progressPct = 0
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                copySafDocumentToCache(context, uri)
            }
            val temp = result.first
            if (temp == null) {
                awaitingResult = false
                progressVisible = false
                snackbarHostState.showSnackbar(result.second ?: "Could not read the selected file.")
            } else {
                val displayName = querySafDisplayName(context, uri)
                val encrypted = BackupCrypto.isEncryptedName(temp.name) ||
                    BackupCrypto.isEncryptedFile(temp)
                if (encrypted) {
                    // Progress pauses here; resumes once the password is entered.
                    progressVisible = false
                    pendingImportFile = temp
                    pendingImportName = displayName
                    showImportPasswordDialog = true
                } else {
                    startRestore(temp, displayName, null)
                }
            }
        }
    }

    // Track service progress + completion while an operation started from this
    // entry is in flight. Existing banners (MainActivity) keep handling events for
    // operations started elsewhere.
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    BackupRestoreService.BROADCAST_PROGRESS -> {
                        if (!awaitingResult) return
                        val raw = intent.getStringExtra(BackupRestoreService.EXTRA_MESSAGE) ?: return
                        val parts = raw.split("|")
                        progressMsg = parts.getOrNull(0) ?: raw
                        parts.getOrNull(1)?.toIntOrNull()?.let { progressPct = it }
                    }
                    BackupRestoreService.BROADCAST_COMPLETE -> {
                        if (!awaitingResult) return
                        awaitingResult = false
                        progressVisible = false
                        val success = intent.getBooleanExtra(BackupRestoreService.EXTRA_SUCCESS, false)
                        val message = intent.getStringExtra(BackupRestoreService.EXTRA_MESSAGE) ?: ""
                        val op = intent.getStringExtra(BackupRestoreService.EXTRA_OPERATION) ?: "backup"
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                message.ifBlank {
                                    if (success) "Done" else "${op.replaceFirstChar { it.uppercase() }} failed"
                                }
                            )
                            // Close the sheet a beat after a successful export/import
                            // so the snackbar is visible; failures keep the sheet open.
                            if (success && op != "restore") {
                                kotlinx.coroutines.delay(1200L)
                                onDone()
                            }
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BackupRestoreService.BROADCAST_PROGRESS)
            addAction(BackupRestoreService.BROADCAST_COMPLETE)
        }
        LocalBroadcastManager.getInstance(context).registerReceiver(receiver, filter)
        onDispose {
            LocalBroadcastManager.getInstance(context).unregisterReceiver(receiver)
        }
    }

    val hasAllFilesAccess = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            @Suppress("DEPRECATION")
            context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsExportSectionLabel("Backups")

            SettingsExportRow(
                title = "Export to file…",
                subtitle = "Pick any location (SAF). No storage permission needed.",
                onClick = { showPasswordDialog = true }
            )

            if (hasAllFilesAccess) {
                SettingsExportRow(
                    title = "Quick export to folder",
                    subtitle = "Save a plain .tar.gz to /sdcard/OpenVM Backup (legacy path)",
                    onClick = {
                        // Legacy path — same service pipeline as Settings → Backup.
                        startQuickExport(null)
                    }
                )
            }

            SettingsExportRow(
                title = "Import backup from file…",
                subtitle = "Restore an exported .ovbk / .tar.gz into a new container",
                onClick = {
                    importLauncher.launch(
                        arrayOf(
                            "application/gzip", "application/x-gzip",
                            "application/x-xz", "application/octet-stream"
                        )
                    )
                }
            )

            if (progressVisible) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Text(
                            text = progressMsg.ifBlank { "Working…" },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { progressPct.coerceIn(0, 100) / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Keep OpenVM in the foreground while the operation runs.",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    // ── Password dialog (export) ────────────────────────────────────────────
    if (showPasswordDialog) {
        ExportPasswordDialog(
            containerName = containerName,
            onDismiss = { showPasswordDialog = false },
            onConfirm = { password ->
                showPasswordDialog = false
                pendingPassword = password
                createFileLauncher.launch(defaultExportName(password))
            },
            onWithoutPassword = {
                showPasswordDialog = false
                pendingPassword = null
                createFileLauncher.launch(defaultExportName(null))
            }
        )
    }

    // ── Password dialog (encrypted import) ──────────────────────────────────
    if (showImportPasswordDialog) {
        ImportPasswordDialog(
            onDismiss = {
                showImportPasswordDialog = false
                pendingImportFile?.delete()
                pendingImportFile = null
                pendingImportName = null
                // No service op was started yet for this import.
                awaitingResult = false
            },
            onConfirm = { password ->
                showImportPasswordDialog = false
                val file = pendingImportFile
                val name = pendingImportName
                pendingImportFile = null
                pendingImportName = null
                if (file != null) {
                    startRestore(file, name, password)
                }
            }
        )
    }
}

/** Section label matching the Settings visual language. */
@Composable
private fun SettingsExportSectionLabel(title: String) {
    Text(
        text = title,
        fontFamily = FontFamily.Default,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        letterSpacing = 0.6.sp,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp, top = 4.dp)
    )
}

/** Row matching the Settings visual language. */
@Composable
private fun SettingsExportRow(
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = title,
                    fontFamily = FontFamily.Default,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        fontFamily = FontFamily.Default,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 14.sp,
                        modifier = Modifier.padding(top = 1.dp)
                    )
                }
            }
            Text(
                text = "›",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant
        )
    }
}

/** Optional-password dialog used by the SAF export flow. */
@Composable
private fun ExportPasswordDialog(
    containerName: String,
    onDismiss: () -> Unit,
    onConfirm: (password: String) -> Unit,
    onWithoutPassword: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export \"$containerName\"") },
        text = {
            Column {
                Text(
                    "Optional password — an encrypted export (.ovbk) can only be " +
                        "restored with it. Without a password the archive is plain " +
                        "and readable by anyone who can access the file.",
                    fontSize = 12.sp
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password (recommended)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(password) }) { Text("Set password") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onWithoutPassword) { Text("No password") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

/** Password dialog for encrypted imports. */
@Composable
private fun ImportPasswordDialog(
    onDismiss: () -> Unit,
    onConfirm: (password: String) -> Unit
) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Encrypted backup") },
        text = {
            Column {
                Text("This archive is password-protected. Enter the password to restore it.", fontSize = 12.sp)
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Backup password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(password) }) { Text("Restore") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/**
 * Copy a SAF document into the app cache with a unique temp name and validate
 * that it looks like an OpenVM backup before restore is offered.
 *
 * @return (file, displayName) on success — file is null on failure with the
 *         second slot carrying a user-readable error.
 */
private fun copySafDocumentToCache(context: Context, uri: Uri): Pair<File?, String?> {
    return try {
        val displayName = querySafDisplayName(context, uri)
        val temp = File(context.cacheDir, "restore_temp_${UUID.randomUUID()}.tar.gz")
        context.contentResolver.openInputStream(uri)?.use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        } ?: run {
            temp.delete()
            return Pair(null, "Could not open the selected file.")
        }
        if (temp.length() == 0L || !BackupArchiveIo.looksLikeBackupArchive(temp)) {
            temp.delete()
            return Pair(
                null,
                "${displayName ?: "The selected file"} is not a valid OpenVM backup archive."
            )
        }
        Pair(temp, displayName)
    } catch (e: Exception) {
        Pair(null, "Failed to load backup: ${e.message}")
    }
}

/** Best-effort display name for a SAF document (used as the restore name hint). */
private fun querySafDisplayName(context: Context, uri: Uri): String? {
    return try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx != -1) cursor.getString(idx) else null
            } else {
                null
            }
        }
    } catch (_: Exception) {
        null
    }
}
