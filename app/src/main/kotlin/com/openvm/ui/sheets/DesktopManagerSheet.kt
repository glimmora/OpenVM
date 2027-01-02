package com.openvm.ui.sheets

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.BackupRestoreService
import com.openvm.ContainerConfig
import com.openvm.ContainerManager
import com.openvm.DesktopOps
import com.openvm.DesktopPackageManager
import com.openvm.MainActivity
import com.openvm.SoftwareOperationResult
import com.openvm.ops.OperationEngine
import com.openvm.ops.OperationKind
import com.openvm.ops.OperationPhase
import com.openvm.ops.OperationRequest
import com.openvm.ops.OperationServiceController
import com.openvm.ops.OpPayloads
import com.openvm.ui.theme.BackgroundDarker
import com.openvm.ui.theme.BackgroundDark
import com.openvm.ui.theme.BackgroundLight
import com.openvm.ui.theme.DEFAULT_ACCENT_HEX
import com.openvm.ui.theme.DividerDark
import com.openvm.ui.theme.DividerLight
import com.openvm.ui.theme.ErrorRed
import com.openvm.ui.theme.MonoFamily
import com.openvm.ui.theme.StrokeDark
import com.openvm.ui.theme.SurfaceElevated
import com.openvm.ui.theme.SurfaceLightElevated
import com.openvm.ui.theme.SuccessGreen
import com.openvm.ui.theme.TextLightPrimary
import com.openvm.ui.theme.TextLightSecondary
import com.openvm.ui.theme.TextPrimary
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.theme.TextOnAccent
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep only the tail of the guest log so long package runs stay cheap. */
private const val MAX_LOG_LINES = 240

/**
 * Kebab "Desktop" sheet — Change / Install / Remove desktop environments on
 * an installed environment:
 *  - [DesktopOps.use] switches the session desktop inline (takes effect on
 *    the next desktop start — GuiRootfsPrep regenerates openvm-launch for
 *    the new DE);
 *  - Install / Remove are queued on [OperationEngine] and run in the
 *    background (foreground-service notification, resumable after process
 *    death) — this sheet only observes the live batch, so dismissing it
 *    never kills the guest package manager mid-run.
 *
 * Distros whose package manager cannot batch (or desktops not packaged for
 * the family) simply hide their row — no dead buttons.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DesktopManagerSheet(
    containerId: String,
    onDismiss: () -> Unit,
    isDarkTheme: Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val containerManager = remember { ContainerManager(context) }
    val ops = remember { DesktopOps(context) }

    val textPrimaryColor = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondaryColor = if (isDarkTheme) TextSecondary else TextLightSecondary
    val dividerColor = if (isDarkTheme) DividerDark else DividerLight
    val backgroundSheetColor = if (isDarkTheme) BackgroundDark else BackgroundLight
    val strokeColor = if (isDarkTheme) StrokeDark else DividerLight
    val logBgColor = if (isDarkTheme) BackgroundDarker else SurfaceLightElevated
    val rowBgColor = if (isDarkTheme) SurfaceElevated else SurfaceLightElevated

    val accentColor = remember {
        val hex = try {
            androidx.preference.PreferenceManager
                .getDefaultSharedPreferences(context)
                .getString("openvm_accent", DEFAULT_ACCENT_HEX) ?: DEFAULT_ACCENT_HEX
        } catch (_: Exception) {
            DEFAULT_ACCENT_HEX
        }
        try {
            Color(android.graphics.Color.parseColor(hex))
        } catch (_: Exception) {
            Color(android.graphics.Color.parseColor(DEFAULT_ACCENT_HEX))
        }
    }

    // ── Resolved container + package manager ──────────────────────────────
    var config by remember { mutableStateOf<ContainerConfig?>(null) }
    var pmId by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    fun reload() {
        scope.launch {
            loading = true
            val data = withContext(Dispatchers.IO) {
                try {
                    val cfg = containerManager.getContainer(containerId)
                    val rootfs = File(containerManager.getContainerRootfsPath(containerId))
                    val pm = com.openvm.PackageManagerRegistry.forRootfsWithFallback(rootfs)
                    Pair(cfg, pm?.id)
                } catch (_: Throwable) {
                    null
                }
            }
            if (data != null) {
                config = data.first
                pmId = data.second
            }
            loading = false
        }
    }

    LaunchedEffect(containerId) { reload() }

    // ── Run state ──────────────────────────────────────────────────────────
    var busy by remember(containerId) { mutableStateOf(false) }
    var logLines by remember(containerId) { mutableStateOf(listOf<String>()) }
    var result by remember(containerId) { mutableStateOf<SoftwareOperationResult?>(null) }

    // ── Desktop-change confirmation + safety backup (v1.13.0) ───────────
    // Pair<DEOption, verb> for the pending Install/Remove; Use (switch)
    // stays one-tap because it only rewrites the config.
    var confirmOp by remember(containerId) { mutableStateOf<Pair<DEOption, String>?>(null) }
    var wantBackup by remember(containerId) { mutableStateOf(false) }
    var snapshotVersion by remember(containerId) { mutableStateOf(0) }

    fun appendLog(line: String) {
        logLines = (logLines + line).takeLast(MAX_LOG_LINES)
    }

    fun run(actionLabel: String, block: suspend () -> SoftwareOperationResult) {
        if (busy) return
        busy = true
        result = null
        appendLog("$actionLabel…")
        scope.launch {
            val res = block()
            busy = false
            result = res
            if (res.ok) {
                reload()
                (context as? MainActivity)?.refreshContainers()
            }
        }
    }

    // ── Background operation engine (Install / Remove batches) ───────────
    // Batches no longer run in this sheet's scope: they are queued on the
    // engine (app-scoped worker + notification + resume store) and the sheet
    // observes the live state — dismissing it never kills proot mid-install.
    val engineOps by OperationEngine.operations.collectAsState()
    val activeOp = remember(engineOps, containerId) {
        OperationEngine.activeOperationFor(containerId)
    }
    val resumableOp = remember(engineOps, containerId) {
        OperationEngine.operationsFor(containerId).firstOrNull()?.takeIf { it.resumable }
    }

    // Verdicts already shown by this sheet instance ("id#attempt"): a
    // terminal op is announced exactly once, and ops that finished before
    // the sheet opened stay quiet (their retry surface is rendered below).
    var reportedTerminalKey by remember(containerId) { mutableStateOf<String?>(null) }

    LaunchedEffect(containerId) {
        val latest = OperationEngine.operationsFor(containerId).firstOrNull()
        if (latest != null && latest.finished) {
            reportedTerminalKey = "${latest.id}#${latest.attempt}"
        }
    }

    // While the sheet is open: announce the container op's verdict, keep the
    // final log tail visible and refresh the recorded-desktops / current-
    // desktop state exactly like the old in-sheet success path did.
    LaunchedEffect(engineOps, containerId) {
        val op = engineOps.firstOrNull { it.request.containerId == containerId }
            ?: return@LaunchedEffect
        if (!op.finished) return@LaunchedEffect
        val key = "${op.id}#${op.attempt}"
        if (reportedTerminalKey == key) return@LaunchedEffect
        reportedTerminalKey = key
        logLines = (logLines + OperationEngine.logLines(op.id)).takeLast(MAX_LOG_LINES)
        result = SoftwareOperationResult(
            op.phase == OperationPhase.COMPLETED,
            op.exitCode ?: -1,
            op.message
        )
        if (op.phase == OperationPhase.COMPLETED) {
            reload()
            (context as? MainActivity)?.refreshContainers()
        }
    }

    /**
     * Queue a confirmed Install / Remove batch on the operation engine. The
     * engine runs it in an application-scoped worker (notification, resumable
     * after process death); this sheet observes progress through
     * [OperationEngine.operations] instead of running the batch itself.
     */
    fun enqueueDesktopBatch(option: DEOption, verb: String) {
        val isInstall = verb == "install"
        val label = ContainerConfig.deLabel(option.id)
        val request = OperationRequest(
            kind = if (isInstall) OperationKind.DESKTOP_INSTALL else OperationKind.DESKTOP_REMOVE,
            containerId = containerId,
            title = if (isInstall) "Installing $label desktop" else "Removing $label desktop",
            payloadJson = OpPayloads.desktop(option.id)
        )
        result = null
        OperationEngine.enqueue(request)
        OperationServiceController.ensureStarted(context)
    }

    /**
     * Confirmed Install/Remove: optionally snapshot the container first, then
     * queue the guest batch on the operation engine. The snapshot reuses the
     * standard export pipeline into app-private storage; the engine op only
     * starts once the backup service reports completion (proot + tar
     * streaming at the same time would thrash the flash and could starve the
     * install).
     */
    fun startConfirmedAction(option: DEOption, verb: String, withBackup: Boolean) {
        val cfgNow = config ?: return
        if (!withBackup) {
            enqueueDesktopBatch(option, verb)
            return
        }
        if (BackupRestoreService.isRunning || busy) return
        val target = com.openvm.DesktopSafetyBackup.nextTargetFile(context, containerId)
        busy = true
        result = null
        appendLog("Safety backup → ${target.name}")
        val prevMark = Triple(
            BackupRestoreService.lastCompleteOperation,
            BackupRestoreService.lastCompleteContainerId,
            BackupRestoreService.lastCompleteSuccess
        )
        BackupRestoreService.startBackupToUri(
            context = context,
            containerId = containerId,
            displayName = cfgNow.name,
            password = null,
            target = Uri.fromFile(target)
        )
        scope.launch {
            // Wait for the service to pick the job up (startForegroundService
            // is async), then wait for it to finish.
            var sawRunning = false
            val startedAt = System.currentTimeMillis()
            while (true) {
                delay(1200)
                if (BackupRestoreService.isRunning) {
                    sawRunning = true
                    continue
                }
                if (sawRunning || System.currentTimeMillis() - startedAt > 10_000) break
            }
            val mark = Triple(
                BackupRestoreService.lastCompleteOperation,
                BackupRestoreService.lastCompleteContainerId,
                BackupRestoreService.lastCompleteSuccess
            )
            val backupOk = mark != prevMark &&
                BackupRestoreService.lastCompleteOperation == "backup" &&
                BackupRestoreService.lastCompleteContainerId == containerId &&
                BackupRestoreService.lastCompleteSuccess == true
            com.openvm.DesktopSafetyBackup.pruneOldSnapshots(context, containerId)
            snapshotVersion++
            busy = false
            if (!backupOk) {
                appendLog("! Safety backup did not complete — desktop change cancelled.")
                result = SoftwareOperationResult(
                    false, -1,
                    "Safety backup failed — no changes were made. Retry without a backup if you accept the risk."
                )
                return@launch
            }
            appendLog("✓ Safety backup saved (${com.openvm.DesktopSafetyBackup.formatBytes(target.length())}).")
            enqueueDesktopBatch(option, verb)
        }
    }

    /** Restore the newest safety snapshot as a NEW environment (never wipes). */
    fun restoreSnapshotAsNew(file: File) {
        val cfgNow = config ?: return
        try {
            val intent = Intent(context, BackupRestoreService::class.java).apply {
                action = BackupRestoreService.ACTION_START_RESTORE
                putExtra(BackupRestoreService.EXTRA_BACKUP_FILE_PATH, file.absolutePath)
                putExtra(BackupRestoreService.EXTRA_ORIGINAL_NAME, "${cfgNow.name} (restore)")
            }
            context.startForegroundService(intent)
            onDismiss()
        } catch (_: Exception) {
            appendLog("! could not start the restore service")
        }
    }

    // Managed desktop options this distro's pm can actually install.
    val options = remember(pmId) {
        val managed = DesktopPackageManager.MANAGED_DESKTOPS.toSet()
        (desktops + windowManagers).filter { it.id in managed }.filter {
            pmId == null || DesktopPackageManager.packagesFor(it.id, pmId!!) != null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = backgroundSheetColor,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .heightIn(min = 280.dp)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // Drag handle to match the other sheets
            Box(
                modifier = Modifier
                    .width(40.dp)
                    .height(4.dp)
                    .background(dividerColor, shape = RoundedCornerShape(2.dp))
                    .align(Alignment.CenterHorizontally)
            )

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "DESKTOP",
                        fontFamily = FontFamily.Default,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = textSecondaryColor,
                        letterSpacing = 0.05.sp
                    )
                    config?.let {
                        Text(
                            text = it.name,
                            fontFamily = FontFamily.Default,
                            fontSize = 13.sp,
                            color = textPrimaryColor,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
                if (busy || activeOp != null) {
                    CircularProgressIndicator(
                        modifier = Modifier.width(20.dp).height(20.dp),
                        strokeWidth = 2.dp,
                        color = accentColor
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (loading) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = accentColor
                )
                Spacer(modifier = Modifier.height(16.dp))
            }

            val cfg = config
            when {
                cfg == null && !loading -> {
                    Text(
                        text = "Environment not found — it may have been deleted.",
                        fontFamily = FontFamily.Default,
                        fontSize = 13.sp,
                        color = textPrimaryColor,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                        Text("Close", fontFamily = FontFamily.Default)
                    }
                }

                cfg != null -> {
                    // ── Current desktop card ──────────────────────────────
                    val currentLabel = if (cfg.de == "none" || cfg.de.isBlank()) {
                        "Minimal (terminal only)"
                    } else {
                        ContainerConfig.deLabel(cfg.de)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(logBgColor)
                            .border(1.dp, strokeColor, RoundedCornerShape(14.dp))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "Current: $currentLabel",
                            fontFamily = FontFamily.Default,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimaryColor
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Changes take effect the next time the desktop starts. " +
                                "Install another desktop to switch — your files stay untouched.",
                            fontFamily = FontFamily.Default,
                            fontSize = 12.sp,
                            color = textSecondaryColor,
                            lineHeight = 17.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "DESKTOPS",
                        fontFamily = FontFamily.Default,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        letterSpacing = 0.1.sp,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    val recorded = remember(cfg) { DesktopOps.recordedDesktops(cfg.software) }

                    options.forEach { option ->
                        val isCurrent = DesktopOps.isCurrent(cfg, option.id)
                        val isInstalled = isCurrent || option.id in recorded
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(rowBgColor)
                                .border(
                                    1.dp,
                                    if (isCurrent) accentColor else Color.Transparent,
                                    RoundedCornerShape(14.dp)
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Image(
                                painter = painterResource(option.iconRes),
                                contentDescription = null,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = option.name,
                                    fontFamily = FontFamily.Default,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textPrimaryColor
                                )
                                Text(
                                    text = option.desc,
                                    fontFamily = FontFamily.Default,
                                    fontSize = 11.sp,
                                    color = textSecondaryColor
                                )
                            }
                            when {
                                isCurrent -> {
                                    Text(
                                        text = "CURRENT",
                                        fontFamily = FontFamily.Default,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = accentColor,
                                        letterSpacing = 0.08.sp
                                    )
                                }
                                isInstalled -> {
                                    Column(horizontalAlignment = Alignment.End) {
                                        Button(
                                            onClick = {
                                                run("Switching to ${option.name}…") {
                                                    ops.use(containerId, option.id)
                                                }
                                            },
                                            enabled = !busy && activeOp == null,
                                            shape = RoundedCornerShape(10.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = accentColor,
                                                contentColor = TextOnAccent
                                            ),
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                                horizontal = 14.dp, vertical = 4.dp
                                            ),
                                            modifier = Modifier.height(30.dp)
                                        ) {
                                            Text("Use", fontSize = 12.sp)
                                        }
                                        TextButton(
                                            onClick = {
                                                confirmOp = option to "remove"
                                                wantBackup = true
                                            },
                                            enabled = !busy && activeOp == null,
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                                horizontal = 14.dp, vertical = 0.dp
                                            ),
                                            modifier = Modifier.height(26.dp)
                                        ) {
                                            Text("Remove", fontSize = 11.sp, color = ErrorRed)
                                        }
                                    }
                                }
                                else -> {
                                    Button(
                                        onClick = {
                                            confirmOp = option to "install"
                                            wantBackup = false
                                        },
                                        enabled = !busy && activeOp == null,
                                        shape = RoundedCornerShape(10.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = accentColor,
                                            contentColor = TextOnAccent,
                                            disabledContainerColor = accentColor.copy(alpha = 0.4f),
                                            disabledContentColor = TextOnAccent
                                        ),
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                            horizontal = 12.dp, vertical = 4.dp
                                        ),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Text("Install", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }

                    if (options.isEmpty()) {
                        Text(
                            text = "No desktop is packaged for this distro's package manager.",
                            fontFamily = FontFamily.Default,
                            fontSize = 12.sp,
                            color = textSecondaryColor
                        )
                    }

                    // ── Safety backup (newest snapshot) ────────────────────
                    val latestSnapshot = remember(snapshotVersion, containerId) {
                        com.openvm.DesktopSafetyBackup.latestSnapshot(context, containerId)
                    }
                    if (latestSnapshot != null && latestSnapshot.isFile) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "SAFETY BACKUP",
                            fontFamily = FontFamily.Default,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = accentColor,
                            letterSpacing = 0.1.sp,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(logBgColor)
                                .border(1.dp, strokeColor, RoundedCornerShape(14.dp))
                                .padding(12.dp)
                        ) {
                            val stamp = remember(latestSnapshot) {
                                runCatching {
                                    SimpleDateFormat("MMM d, yyyy HH:mm", Locale.US)
                                        .format(Date(latestSnapshot.lastModified()))
                                }.getOrDefault("")
                            }
                            Text(
                                text = "Latest snapshot",
                                fontFamily = FontFamily.Default,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textPrimaryColor
                            )
                            Text(
                                text = "${com.openvm.DesktopSafetyBackup.formatBytes(latestSnapshot.length())} · $stamp",
                                fontFamily = FontFamily.Default,
                                fontSize = 11.sp,
                                color = textSecondaryColor,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row {
                                OutlinedButton(
                                    onClick = { restoreSnapshotAsNew(latestSnapshot) },
                                    enabled = !busy && activeOp == null,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                        horizontal = 12.dp, vertical = 4.dp
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(32.dp)
                                ) {
                                    Text("Restore as new", fontSize = 11.sp)
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = {
                                        try {
                                            latestSnapshot.delete()
                                        } catch (_: Exception) {
                                        }
                                        snapshotVersion++
                                    },
                                    enabled = !busy && activeOp == null,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                        horizontal = 12.dp, vertical = 4.dp
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(32.dp)
                                ) {
                                    Text("Delete", fontSize = 11.sp, color = ErrorRed)
                                }
                            }
                            Text(
                                text = "Restoring never overwrites this environment — it creates a new one from the snapshot.",
                                fontFamily = FontFamily.Default,
                                fontSize = 10.sp,
                                color = textSecondaryColor,
                                lineHeight = 14.sp,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                    }

                    // ── Live batch (engine) + guest log area ──────────
                    val activeLog = activeOp?.let { OperationEngine.logLines(it.id) }.orEmpty()
                    val displayLog = if (activeLog.isEmpty()) logLines else logLines + activeLog
                    if (busy || activeOp != null || displayLog.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        val logScroll = rememberScrollState()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(logBgColor)
                                .border(1.dp, strokeColor, RoundedCornerShape(14.dp))
                                .padding(12.dp)
                        ) {
                            activeOp?.let { op ->
                                val statusText = if (op.phase == OperationPhase.QUEUED) {
                                    "Queued — waiting to start…"
                                } else {
                                    op.detail.ifBlank { "Running…" }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = op.request.title,
                                            fontFamily = FontFamily.Default,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textPrimaryColor
                                        )
                                        Text(
                                            text = statusText,
                                            fontFamily = FontFamily.Default,
                                            fontSize = 11.sp,
                                            color = textSecondaryColor,
                                            modifier = Modifier.padding(top = 2.dp)
                                        )
                                    }
                                    TextButton(
                                        onClick = { OperationEngine.cancel(op.id) },
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                            horizontal = 12.dp, vertical = 0.dp
                                        ),
                                        modifier = Modifier.height(26.dp)
                                    ) {
                                        Text("Cancel", fontSize = 11.sp, color = ErrorRed)
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                if (op.progress in 0f..1f) {
                                    LinearProgressIndicator(
                                        progress = { op.progress },
                                        modifier = Modifier.fillMaxWidth().height(3.dp),
                                        color = accentColor
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier.fillMaxWidth().height(3.dp),
                                        color = accentColor
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                            }
                            if (displayLog.isNotEmpty()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 72.dp, max = 120.dp)
                                        .verticalScroll(logScroll)
                                ) {
                                    displayLog.forEach { line ->
                                        Text(
                                            text = line,
                                            fontFamily = MonoFamily,
                                            fontSize = 11.sp,
                                            lineHeight = 15.sp,
                                            color = when {
                                                line.startsWith("!") -> ErrorRed
                                                line.startsWith("✓") -> SuccessGreen
                                                else -> textSecondaryColor
                                            }
                                        )
                                    }
                                }
                            }
                        }
                        LaunchedEffect(displayLog.size) {
                            logScroll.animateScrollTo(logScroll.maxValue)
                        }
                    }

                    // ── Result row ────────────────────────────────────────
                    result?.let { res ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = if (res.ok) "✓ ${res.message}" else "! ${res.message}",
                            fontFamily = FontFamily.Default,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (res.ok) SuccessGreen else ErrorRed
                        )
                    }

                    // ── Resumable batch (failed / cancelled / interrupted) ─
                    if (activeOp == null) {
                        resumableOp?.let { op ->
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(rowBgColor)
                                    .border(1.dp, strokeColor, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = op.request.title,
                                        fontFamily = FontFamily.Default,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textSecondaryColor
                                    )
                                    val failed = op.phase == OperationPhase.FAILED
                                    Text(
                                        text = if (failed) "! ${op.message}" else op.message,
                                        fontFamily = FontFamily.Default,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (failed) ErrorRed else textPrimaryColor,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        OperationEngine.retry(op.id)
                                        OperationServiceController.ensureStarted(context)
                                    },
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                        horizontal = 12.dp, vertical = 0.dp
                                    ),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text(
                                        "Retry",
                                        fontSize = 12.sp,
                                        color = accentColor,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                TextButton(
                                    onClick = { OperationEngine.dismiss(op.id) },
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                        horizontal = 12.dp, vertical = 0.dp
                                    ),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text("Dismiss", fontSize = 12.sp, color = textSecondaryColor)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    HorizontalDivider(thickness = 1.dp, color = dividerColor)
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Close", fontFamily = FontFamily.Default)
                    }
                }
            }

            // ── Install / Remove confirmation (with optional safety backup) ─
            confirmOp?.let { (option, verb) ->
                val isInstall = verb == "install"
                AlertDialog(
                    onDismissRequest = { if (!busy) confirmOp = null },
                    containerColor = backgroundSheetColor,
                    title = {
                        Text(
                            text = if (isInstall) "Install ${option.name}?" else "Remove ${option.name}?",
                            fontFamily = FontFamily.Default,
                            color = textPrimaryColor
                        )
                    },
                    text = {
                        Column {
                            Text(
                                text = if (isInstall) {
                                    "The package manager will download and install ${option.name} " +
                                        "into this environment. Your files and settings stay " +
                                        "untouched; the desktop applies on the next start."
                                } else {
                                    "Uninstalls the ${option.name} packages from this " +
                                        "environment. Personal files in /home stay."
                                },
                                fontFamily = FontFamily.Default,
                                fontSize = 13.sp,
                                color = textSecondaryColor,
                                lineHeight = 18.sp
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = wantBackup,
                                    onCheckedChange = { wantBackup = it },
                                    enabled = !busy
                                )
                                Text(
                                    text = "Create a safety backup first (.ovbk)",
                                    fontFamily = FontFamily.Default,
                                    fontSize = 13.sp,
                                    color = textPrimaryColor
                                )
                            }
                            Text(
                                text = "The snapshot streams to the app's private storage and " +
                                    "can be restored as a new environment from this sheet. " +
                                    "The desktop change starts only after the backup finishes.",
                                fontFamily = FontFamily.Default,
                                fontSize = 11.sp,
                                color = textSecondaryColor,
                                lineHeight = 15.sp
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val op = confirmOp
                                confirmOp = null
                                if (op != null) {
                                    startConfirmedAction(op.first, op.second, wantBackup)
                                }
                            },
                            enabled = !busy && activeOp == null
                        ) {
                            Text(
                                text = if (isInstall) "Install" else "Remove",
                                color = if (isInstall) accentColor else ErrorRed,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmOp = null }) {
                            Text("Cancel", color = textSecondaryColor)
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
