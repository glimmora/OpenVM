package com.openvm.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.preference.PreferenceManager
import com.openvm.DiagnosticsCenter
import com.openvm.ContainerManager
import com.openvm.PackageManagerRegistry
import com.openvm.ProotBinary
import com.openvm.ProotRunner
import com.openvm.SetupLogSupport
import com.openvm.StorageHousekeeping
import com.openvm.ui.theme.BackgroundDark
import com.openvm.ui.theme.BackgroundLight
import com.openvm.ui.theme.ErrorRed
import com.openvm.ui.theme.SuccessGreen
import com.openvm.ui.theme.TextLightPrimary
import com.openvm.ui.theme.TextLightSecondary
import com.openvm.ui.theme.TextPrimary
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.theme.Yellow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.io.File
import java.util.Date
import java.util.Locale

/**
 * Full-screen local diagnostics overlay (settings-screen pattern).
 *
 * Shows runtime self-checks (engine binaries, guest rootfs, DNS, disk space,
 * logs), a persisted setup-log viewer with Copy/Export (SAF), and a one-tap
 * repair that reuses the existing repair utilities. Everything is on-device;
 * no network calls are made by this screen (repair step 4 may use pacman's
 * own network, only on Artix rootfs, only with the user's confirmation).
 */
@Composable
fun DiagnosticsScreen(onClose: () -> Unit, containerId: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Task outcomes surface as dialogs; clipboard status is an inline UI state
    // (project policy: no Snackbars/Toasts).
    var resultMessage by remember { mutableStateOf<String?>(null) }
    var copyStatus by remember { mutableStateOf<String?>(null) }

    // Same theme rule as MainScreen: prefs "openvm_theme" (light/dark/system).
    val appTheme = remember {
        try {
            PreferenceManager.getDefaultSharedPreferences(context)
                .getString("openvm_theme", "system") ?: "system"
        } catch (e: Exception) {
            Log.w("DiagnosticsScreen", "theme prefs read failed: ${e.message}")
            "system"
        }
    }
    val isDarkTheme = when (appTheme) {
        "light" -> false
        "dark" -> true
        else -> androidx.compose.foundation.isSystemInDarkTheme()
    }

    val background = if (isDarkTheme) BackgroundDark else BackgroundLight
    val textPrimary = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondary = if (isDarkTheme) TextSecondary else TextLightSecondary
    val dividerColor = settingsRowDividerColor(isDarkTheme)

    var checks by remember { mutableStateOf<List<DiagnosticsCenter.CheckResult>>(emptyList()) }
    var checking by remember { mutableStateOf(true) }
    var rawLogText by remember { mutableStateOf("") }
    var repairRunning by remember { mutableStateOf(false) }
    var showRepairConfirm by remember { mutableStateOf(false) }
    var checkGeneration by remember { mutableStateOf(0) }

    LaunchedEffect(containerId, checkGeneration) {
        checking = true
        val loaded = withContext(Dispatchers.IO) {
            try {
                DiagnosticsCenter.runtimeChecks(context, containerId)
            } catch (t: Throwable) {
                Log.w("DiagnosticsScreen", "runtimeChecks failed: ${t.message}")
                listOf(
                    DiagnosticsCenter.CheckResult(
                        "Runtime checks",
                        DiagnosticsCenter.Status.FAIL,
                        "Checks could not run: ${t.message}"
                    )
                )
            }
        }
        checks = loaded
        rawLogText = withContext(Dispatchers.IO) {
            try {
                SetupLogSupport.loadSetupLogText(containerId)
            } catch (t: Throwable) {
                Log.w("DiagnosticsScreen", "loadSetupLogText failed: ${t.message}")
                ""
            }
        }
        checking = false
    }

    // Persisted-log view: strip ANSI and hide install noise for readability.
    val displayLog = remember(rawLogText) {
        rawLogText.lineSequence()
            .map { SetupLogSupport.stripAnsi(it) }
            .filter { it.isNotBlank() && !SetupLogSupport.isInstallLogNoise(it) }
            .toList()
            .takeLast(200)
            .joinToString("\n")
    }

    fun runRepair() {
        scope.launch {
            repairRunning = true
            val result = DiagnosticsCenter.repair(context, containerId)
            repairRunning = false
            resultMessage = if (result.isSuccess) {
                "Repair completed. Steps were written to the persisted log."
            } else {
                "Repair failed: ${result.exceptionOrNull()?.message ?: "unknown error"}"
            }
            checkGeneration++ // refresh checks + log view after repair
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null) {
            // User canceled the SAF picker — nothing to report.
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                DiagnosticsCenter.exportSnapshot(context, containerId, uri)
            }
            resultMessage = if (result.isSuccess) {
                "Snapshot exported."
            } else {
                "Export failed: ${result.exceptionOrNull()?.message ?: "unknown error"}"
            }
        }
    }

    fun exportSnapshot() {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val bucket = containerId?.trim()?.takeIf { it.isNotEmpty() } ?: "general"
        exportLauncher.launch("openvm-diagnostics-${bucket}-$stamp.txt")
    }

    // ── Storage housekeeping (per-environment, v1.13.0) ────────────────
    var rootfsBytes by remember(containerId) { mutableStateOf<Long?>(null) }
    var cacheCleanRunning by remember(containerId) { mutableStateOf(false) }
    var storageNote by remember(containerId) { mutableStateOf<String?>(null) }
    var cacheCleanSupported by remember(containerId) { mutableStateOf(false) }

    fun currentRootfs(): File? = containerId?.let { cid ->
        try {
            val f = File(ContainerManager(context).getContainerRootfsPath(cid))
            if (f.isDirectory) f else null
        } catch (_: Throwable) {
            null
        }
    }

    fun refreshRootfsSize() {
        val root = currentRootfs() ?: run {
            rootfsBytes = null
            return
        }
        scope.launch {
            rootfsBytes = withContext(Dispatchers.IO) {
                StorageHousekeeping.dirSizeBytes(root)
            }
        }
    }

    fun runCacheClean() {
        if (cacheCleanRunning || containerId == null) return
        val root = currentRootfs() ?: return
        scope.launch {
            cacheCleanRunning = true
            storageNote = null
            val before = withContext(Dispatchers.IO) { StorageHousekeeping.dirSizeBytes(root) }
            val exit = withContext(Dispatchers.IO) {
                val pm = PackageManagerRegistry.forRootfsWithFallback(root)
                val cmd = pm?.let { StorageHousekeeping.cleanCacheCommandFor(it.id) }
                if (cmd == null) {
                    null
                } else {
                    try {
                        ProotRunner(context, {}, ProotBinary.Purpose.SETUP)
                            .executeCommand(root.absolutePath, cmd)
                    } catch (_: Throwable) {
                        -1
                    }
                }
            }
            val after = withContext(Dispatchers.IO) { StorageHousekeeping.dirSizeBytes(root) }
            rootfsBytes = after
            cacheCleanRunning = false
            storageNote = when (exit) {
                null -> "This distro has no known package cache to clean."
                0 -> {
                    val freed = (before - after).coerceAtLeast(0L)
                    "Package caches cleaned — reclaimed ${StorageHousekeeping.formatBytes(freed)}."
                }
                else -> "Cache clean exited with code $exit — see the guest log in Repair."
            }
        }
    }

    // Initial size + pm probe for the container this screen was opened for.
    LaunchedEffect(containerId) {
        if (containerId != null) {
            refreshRootfsSize()
            val root = currentRootfs()
            cacheCleanSupported = root != null && withContext(Dispatchers.IO) {
                val pm = root?.let { PackageManagerRegistry.forRootfsWithFallback(it) }
                pm != null && StorageHousekeeping.cleanCacheCommandFor(pm.id) != null
            }
        }
    }

    BackHandler { onClose() }

    Box(modifier = Modifier.fillMaxSize()) {
        Surface(modifier = Modifier.fillMaxSize(), color = background) {
            Column(modifier = Modifier.fillMaxSize()) {
                // ── Header (settings-screen pattern) ──
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(background)
                        .statusBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(background)
                            .padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onClose) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Close",
                                tint = textPrimary
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Diagnostics",
                                fontFamily = FontFamily.Default,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary,
                                lineHeight = 22.sp
                            )
                            Text(
                                text = if (containerId != null) {
                                    "Container: $containerId"
                                } else {
                                    "Self-checks, logs and repair"
                                },
                                fontFamily = FontFamily.Default,
                                fontSize = 12.sp,
                                color = textSecondary,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                    HorizontalDivider(thickness = 1.dp, color = dividerColor)
                }

                // ── Body ──
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(background)
                        // Keep the action buttons above the system navigation
                        // bar (back / home / recents).
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 16.dp)
                ) {
                    SettingsSectionLabel("Runtime checks")
                    SettingsGroupCard {
                        if (checking) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 12.dp)
                                )
                                Text(
                                    text = "Running checks…",
                                    fontSize = 12.sp,
                                    color = textSecondary
                                )
                            }
                        } else {
                            // One-line summary so failures are visible without
                            // tapping through every row (FAIL rows start expanded).
                            val failCount = checks.count { it.status == DiagnosticsCenter.Status.FAIL }
                            val warnCount = checks.count { it.status == DiagnosticsCenter.Status.WARN }
                            Text(
                                text = when {
                                    failCount > 0 -> "$failCount failed, $warnCount warning(s) — " +
                                        "see the expanded rows; Repair fixes what it can."
                                    warnCount > 0 -> "No failures, $warnCount warning(s)."
                                    else -> "All checks passed."
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = when {
                                    failCount > 0 -> ErrorRed
                                    warnCount > 0 -> Yellow
                                    else -> SuccessGreen
                                },
                                modifier = Modifier.padding(start = 28.dp, end = 4.dp, top = 10.dp)
                            )
                            checks.forEachIndexed { index, result ->
                                CheckResultRow(
                                    result = result,
                                    isDarkTheme = isDarkTheme,
                                    showDivider = index < checks.lastIndex
                                )
                            }
                        }
                    }

                    SettingsSectionLabel("Storage")
                    SettingsGroupCard {
                        if (containerId == null) {
                            Text(
                                text = "Open this screen from an environment's kebab menu to " +
                                    "see its disk usage.",
                                fontSize = 12.sp,
                                color = textSecondary,
                                modifier = Modifier.padding(horizontal = 28.dp, vertical = 10.dp)
                            )
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 28.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Root filesystem",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textPrimary
                                    )
                                    Text(
                                        text = rootfsBytes?.let { StorageHousekeeping.formatBytes(it) }
                                            ?: "Measuring…",
                                        fontSize = 11.sp,
                                        color = textSecondary,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                                if (cacheCleanRunning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 28.dp, end = 12.dp, top = 4.dp, bottom = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { refreshRootfsSize() },
                                    enabled = !cacheCleanRunning,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        Icons.Filled.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        "Re-measure",
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(start = 6.dp)
                                    )
                                }
                                OutlinedButton(
                                    onClick = { runCacheClean() },
                                    enabled = !cacheCleanRunning && cacheCleanSupported,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        Icons.Filled.Save,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        "Clean caches",
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(start = 6.dp)
                                    )
                                }
                            }
                            if (storageNote != null) {
                                Text(
                                    text = storageNote.orEmpty(),
                                    fontSize = 11.sp,
                                    color = textSecondary,
                                    modifier = Modifier.padding(start = 28.dp, end = 12.dp, bottom = 10.dp)
                                )
                            }
                        }
                    }

                    SettingsSectionLabel("Logs")
                    SettingsGroupCard {
                        if (repairRunning) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Text(
                                    text = "Repairing… (steps are written to the log)",
                                    fontSize = 12.sp,
                                    color = textSecondary,
                                    modifier = Modifier.padding(start = 12.dp)
                                )
                            }
                        }
                        Text(
                            text = displayLog.ifBlank { "No persisted logs yet." },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            color = textSecondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp, horizontal = 2.dp)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp, top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    copyStatus = try {
                                        val clipboard = context.getSystemService(
                                            Context.CLIPBOARD_SERVICE
                                        ) as ClipboardManager
                                        clipboard.setPrimaryClip(
                                            ClipData.newPlainText(
                                                "OpenVM log",
                                                displayLog.ifBlank { rawLogText }
                                            )
                                        )
                                        "Log copied to clipboard"
                                    } catch (e: Exception) {
                                        Log.w("DiagnosticsScreen", "copy log failed: ${e.message}")
                                        "Copy failed: ${e.message ?: "clipboard unavailable"}"
                                    }
                                },
                                enabled = displayLog.isNotBlank() || rawLogText.isNotBlank(),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    Icons.Filled.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    "Copy",
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(start = 6.dp)
                                )
                            }
                            OutlinedButton(
                                onClick = { exportSnapshot() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    Icons.Filled.Save,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    "Export",
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(start = 6.dp)
                                )
                            }
                        }
                        if (copyStatus != null) {
                            Text(
                                text = copyStatus.orEmpty(),
                                fontSize = 11.sp,
                                color = textSecondary,
                                modifier = Modifier.padding(bottom = 10.dp)
                            )
                        }
                    }

                    SettingsSectionLabel("Repair")
                    SettingsGroupCard {
                        SettingsNavRow(
                            title = "Run repair",
                            subtitle = "bin/sh, dpkg locks, DNS rewrite, Artix glibc, username sync",
                            onClick = { showRepairConfirm = true },
                            isDarkTheme = isDarkTheme,
                            trailing = {
                                Icon(
                                    Icons.Filled.Build,
                                    contentDescription = null,
                                    tint = textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                        SettingsNavRow(
                            title = "Re-run checks",
                            subtitle = "Refresh all diagnostics",
                            onClick = { checkGeneration++ },
                            isDarkTheme = isDarkTheme,
                            showDivider = false,
                            trailing = {
                                Icon(
                                    Icons.Filled.Refresh,
                                    contentDescription = null,
                                    tint = textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                    }
                }
            }
        }
    }

    if (resultMessage != null) {
        AlertDialog(
            onDismissRequest = { resultMessage = null },
            title = { Text("Diagnostics") },
            text = { Text(resultMessage.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { resultMessage = null }) {
                    Text("OK")
                }
            }
        )
    }

    if (showRepairConfirm) {
        AlertDialog(
            onDismissRequest = { if (!repairRunning) showRepairConfirm = false },
            title = { Text("Run repair?") },
            text = {
                Text(
                    "This runs the built-in local repairs: /bin/sh symlink, dpkg lock cleanup, " +
                        "resolv.conf rewrite (8.8.8.8 / 1.1.1.1), Artix glibc refresh " +
                        "(Artix only; needs network) and guest username sync. " +
                        "Every step is written to the persisted log."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRepairConfirm = false
                        runRepair()
                    },
                    enabled = !repairRunning
                ) {
                    Text("Run")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRepairConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun CheckResultRow(
    result: DiagnosticsCenter.CheckResult,
    isDarkTheme: Boolean,
    showDivider: Boolean
) {
    // FAIL rows start expanded so the failure detail (and its fix) is visible
    // without an extra tap; the state resets when the result list refreshes.
    var expanded by remember(result) {
        mutableStateOf(result.status == DiagnosticsCenter.Status.FAIL)
    }
    val (icon, tint, statusLabel) = when (result.status) {
        DiagnosticsCenter.Status.OK -> Triple(Icons.Filled.CheckCircle, SuccessGreen, "OK")
        DiagnosticsCenter.Status.WARN -> Triple(Icons.Filled.Warning, Yellow, "WARN")
        DiagnosticsCenter.Status.FAIL -> Triple(Icons.Filled.Error, ErrorRed, "FAIL")
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = statusLabel,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = result.name,
                    fontFamily = FontFamily.Default,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = statusLabel,
                    fontFamily = FontFamily.Default,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tint
                )
            }
            Text(
                text = if (expanded) "▲" else "▼",
                fontSize = 10.sp,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (expanded) {
            Text(
                text = result.detail,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                lineHeight = 14.sp,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(start = 28.dp, end = 4.dp, bottom = 10.dp)
            )
        }
        if (showDivider) {
            HorizontalDivider(thickness = 0.5.dp, color = settingsRowDividerColor(isDarkTheme))
        }
    }
}
