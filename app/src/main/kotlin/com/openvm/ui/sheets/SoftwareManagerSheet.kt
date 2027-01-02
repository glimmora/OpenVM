package com.openvm.ui.sheets

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.Bootstrap
import com.openvm.ContainerConfig
import com.openvm.ContainerManager
import com.openvm.GuestServices
import com.openvm.MainActivity
import com.openvm.PackageManagerRegistry
import com.openvm.PmInfo
import com.openvm.SoftwareManagerMode
import com.openvm.SoftwareOperationResult
import com.openvm.SoftwareOps
import com.openvm.SoftwarePackageManager
import com.openvm.ops.OpPayloads
import com.openvm.ops.OperationEngine
import com.openvm.ops.OperationKind
import com.openvm.ops.OperationPhase
import com.openvm.ops.OperationRequest
import com.openvm.ops.OperationServiceController
import com.openvm.ui.components.SoftwareCard
import com.openvm.ui.components.SoftwareCatalog
import com.openvm.ui.theme.DEFAULT_ACCENT_HEX
import com.openvm.ui.theme.BackgroundDarker
import com.openvm.ui.theme.BackgroundDark
import com.openvm.ui.theme.BackgroundLight
import com.openvm.ui.theme.DividerDark
import com.openvm.ui.theme.DividerLight
import com.openvm.ui.theme.ErrorRed
import com.openvm.ui.theme.MonoFamily
import com.openvm.ui.theme.StrokeDark
import com.openvm.ui.theme.SurfaceLightElevated
import com.openvm.ui.theme.SuccessGreen
import com.openvm.ui.theme.TextLightPrimary
import com.openvm.ui.theme.TextLightSecondary
import com.openvm.ui.theme.TextPrimary
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.theme.TextOnAccent
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep only the tail of the guest log so multi-hundred-line installs stay cheap. */
private const val MAX_LOG_LINES = 240

/**
 * Best-effort LAN IPv4 of this phone (no permission needed) for the SSH
 * connect hint; null when no non-loopback address is up.
 */
private fun deviceLanIp(): String? = try {
    java.net.NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { nif -> nif.interfaceAddresses.asSequence() }
        .mapNotNull { it.address }
        .filter { it is java.net.Inet4Address && !it.isLoopbackAddress }
        .map { it.hostAddress }
        .firstOrNull { it?.startsWith("127.") == false }
} catch (_: Exception) {
    null
}

/**
 * Install / Remove software sheet opened from the environment-card kebab
 * (I-04 overflow menu). One sheet, two modes:
 *  - [SoftwareManagerMode.INSTALL]: catalog tiles (filtered to what the
 *    distro's package manager actually packages) + a free-text package name
 *    field; one batched guest install for the whole selection.
 *  - [SoftwareManagerMode.REMOVE]: tiles for the apps recorded in
 *    [ContainerConfig.software] + free-text for arbitrary installed
 *    packages; removal keeps the user's personal files in /home.
 *
 * Distros without a usable package manager still open the sheet (never a
 * dead kebab entry) — they get a friendly explanation and a terminal hint.
 *
 * Batches run app-scoped in the operation engine
 * ([com.openvm.ops.OperationEngine]) and survive sheet dismissal; this sheet
 * observes their progress, log and verdict and offers cancel / retry.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SoftwareManagerSheet(
    containerId: String,
    mode: SoftwareManagerMode,
    onDismiss: () -> Unit,
    isDarkTheme: Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val containerManager = remember { ContainerManager(context) }
    val ops = remember { SoftwareOps(context) }

    val textPrimaryColor = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondaryColor = if (isDarkTheme) TextSecondary else TextLightSecondary
    val dividerColor = if (isDarkTheme) DividerDark else DividerLight
    val backgroundSheetColor = if (isDarkTheme) BackgroundDark else BackgroundLight
    val strokeColor = if (isDarkTheme) StrokeDark else DividerLight
    val logBgColor = if (isDarkTheme) BackgroundDarker else SurfaceLightElevated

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
    var pm by remember { mutableStateOf<PmInfo?>(null) }
    var loading by remember { mutableStateOf(true) }

    fun reload() {
        scope.launch {
            loading = true
            val data = withContext(Dispatchers.IO) {
                try {
                    val cfg = containerManager.getContainer(containerId)
                    val rootfs = File(containerManager.getContainerRootfsPath(containerId))
                    val pmInfo = if (rootfs.isDirectory) {
                        PackageManagerRegistry.forRootfsWithFallback(rootfs)
                    } else {
                        null
                    }
                    Pair(cfg, pmInfo)
                } catch (_: Throwable) {
                    null
                }
            }
            if (data != null) {
                config = data.first
                pm = data.second
            }
            loading = false
        }
    }

    LaunchedEffect(containerId) { reload() }

    // ── Selection state (reset per container+mode) ───────────────────────
    var selectedIds by remember(containerId, mode) { mutableStateOf(setOf<String>()) }
    var extraNames by remember(containerId, mode) { mutableStateOf(listOf<String>()) }
    var freeTextInput by remember(containerId, mode) { mutableStateOf("") }
    var logLines by remember(containerId, mode) { mutableStateOf(listOf<String>()) }
    var result by remember(containerId, mode) { mutableStateOf<SoftwareOperationResult?>(null) }

    // ── Background batch engine state ────────────────────────────────────
    // Batches no longer run inside this sheet's scope: the sheet enqueues
    // them into [OperationEngine] (app-scoped worker + foreground-service
    // notification, survives dismissal) and only observes. Collecting the
    // StateFlow starts from its current value, so a freshly opened sheet
    // immediately sees a batch already queued or running for this container.
    val engineOps by OperationEngine.operations.collectAsState()
    val activeOp = engineOps.firstOrNull { it.active && it.request.containerId == containerId }
    val batchRunning = activeOp != null

    // The batch this sheet follows: the one enqueued here, or the container's
    // active batch picked up on reopen (mid-run). Following keeps the log
    // tail and verdict visible once the batch reaches a terminal phase.
    var followedOpId by remember(containerId) { mutableStateOf<String?>(null) }
    val followedOp = followedOpId?.let { id -> engineOps.firstOrNull { it.id == id } } ?: activeOp

    // Reopen mid-run: adopt the running batch so its progress, log and
    // verdict are surfaced here.
    LaunchedEffect(activeOp?.id) {
        activeOp?.let { followedOpId = it.id }
    }

    // Terminal verdict of the followed batch while the sheet is open: same
    // result banner the inline path used, plus the installed-set refresh
    // (config re-read + card-registry refresh) the old success path ran.
    LaunchedEffect(followedOp?.id, followedOp?.phase) {
        val op = followedOp ?: return@LaunchedEffect
        if (op.finished) {
            result = SoftwareOperationResult(
                ok = op.phase == OperationPhase.COMPLETED,
                exitCode = op.exitCode ?: -1,
                message = op.message.ifBlank {
                    if (op.phase == OperationPhase.COMPLETED) "Completed." else "Batch stopped."
                }
            )
            if (op.phase == OperationPhase.COMPLETED) {
                reload()
                (context as? MainActivity)?.refreshContainers()
            }
        }
    }

    // Most recent batch for this container stopped without succeeding and
    // nothing is active: offer a one-tap retry of the same payload.
    val retryableOp = if (activeOp == null) {
        engineOps.firstOrNull { it.request.containerId == containerId }?.takeIf { it.resumable }
    } else {
        null
    }

    // Merged log-area input: sheet-local lines (sshd service actions, input
    // validation notes) plus the engine's live tail of the followed batch.
    val batchLog = followedOp?.let { OperationEngine.logLines(it.id) }.orEmpty()
    val displayLog = logLines + batchLog

    // ── Services panel state (sshd) ───────────────────────────────────────
    // null = not installed / unknown; true/false = probed daemon state.
    var sshdState by remember(containerId) { mutableStateOf<Boolean?>(null) }
    var sshBusy by remember(containerId) { mutableStateOf(false) }
    var sshCopiedKey by remember(containerId) { mutableStateOf<String?>(null) }

    // Snapshot-state writes from the IO log thread are safe (Compose
    // snapshots are thread-safe); lines arrive sequentially from one runner.
    fun appendLog(line: String) {
        logLines = (logLines + line).takeLast(MAX_LOG_LINES)
    }

    fun probeSshState() {
        scope.launch {
            sshdState = ops.sshdRunning(containerId)
        }
    }

    fun runSshAction(start: Boolean) {
        if (sshBusy || batchRunning) return
        sshBusy = true
        appendLog(if (start) "Starting SSH service…" else "Stopping SSH service…")
        scope.launch {
            val res = ops.sshdServiceAction(containerId, start) { line -> appendLog(line) }
            sshBusy = false
            result = res
            sshdState = ops.sshdRunning(containerId)
        }
    }

    fun copyServiceCommand(key: String, value: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(key, value))
            sshCopiedKey = key
            scope.launch {
                delay(2000)
                if (sshCopiedKey == key) sshCopiedKey = null
            }
        } catch (_: Exception) {
            appendLog("! clipboard copy failed")
        }
    }

    fun addFreeTextPackage() {
        val name = freeTextInput.trim()
        if (name.isEmpty() || batchRunning) return
        if (!SoftwarePackageManager.isPlausiblePackageName(name)) {
            appendLog("! '$name' is not a valid package name (spaces are not allowed)")
            return
        }
        if (name !in extraNames && name !in selectedIds) {
            extraNames = extraNames + name
        }
        freeTextInput = ""
    }

    val selectionCount = selectedIds.size + extraNames.size

    fun runOperation() {
        if (batchRunning || selectionCount == 0) return
        val ids = selectedIds.toList()
        val extras = extraNames.toList()
        result = null
        // Hand the whole batch to the app-scoped engine: it survives sheet
        // dismissal (foreground service + notification) and this sheet
        // observes progress, log and verdict from the engine state above.
        val request = OperationRequest(
            kind = if (mode == SoftwareManagerMode.INSTALL) {
                OperationKind.SOFTWARE_INSTALL
            } else {
                OperationKind.SOFTWARE_REMOVE
            },
            containerId = containerId,
            title = if (mode == SoftwareManagerMode.INSTALL) {
                "Installing software"
            } else {
                "Removing software"
            },
            payloadJson = OpPayloads.software(ids, extras)
        )
        val opId = OperationEngine.enqueue(request)
        followedOpId = opId
        OperationServiceController.ensureStarted(context)
    }

    val catalog = remember { SoftwareCatalog.defaultCatalogue() }
    val catalogById = remember { catalog.associateBy { it.id } }
    val pmId = pm?.id

    // INSTALL: only apps the distro actually packages; already-installed ids
    // drop out of the grid (free text still covers reinstalls).
    val installChoices = remember(pmId, config) {
        if (pmId == null) {
            emptyList()
        } else {
            val installed = config?.software?.toSet() ?: emptySet()
            catalog.filter {
                SoftwarePackageManager.packageNameFor(it.id, pmId) != null && it.id !in installed
            }
        }
    }

    // REMOVE: recorded software ids resolved to friendly display names.
    val removeChoices = remember(config) {
        config?.software.orEmpty().map { id ->
            Bootstrap.Choice(id = id, label = catalogById[id]?.label ?: id)
        }
    }

    val title = if (mode == SoftwareManagerMode.INSTALL) "INSTALL SOFTWARE" else "REMOVE SOFTWARE"
    val ctaLabel = if (mode == SoftwareManagerMode.INSTALL) {
        "Install $selectionCount package" + (if (selectionCount == 1) "" else "s")
    } else {
        "Remove $selectionCount package" + (if (selectionCount == 1) "" else "s")
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = backgroundSheetColor,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        // Rounded shape ramp: sheets ride the large 24dp top step.
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .heightIn(min = 280.dp)
                // Never overlap the IME (free-text field) or the system nav bar.
                .imePadding()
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
                        text = title,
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
                if (batchRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.width(20.dp).height(20.dp),
                        strokeWidth = 2.dp,
                        color = accentColor
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Last batch for this environment failed or was cancelled and
            // nothing is active: compact retry row (re-runs the same payload).
            retryableOp?.let { op ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(logBgColor)
                        .border(1.dp, strokeColor, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = op.message.ifBlank { "Last batch did not finish." },
                        fontFamily = FontFamily.Default,
                        fontSize = 12.sp,
                        color = ErrorRed,
                        lineHeight = 16.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            OperationEngine.retry(op.id)
                            OperationServiceController.ensureStarted(context)
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = 14.dp, vertical = 4.dp
                        ),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("Retry", fontSize = 12.sp)
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            if (loading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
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
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Close", fontFamily = FontFamily.Default)
                    }
                }

                // No pm / pm cannot batch-install-or-remove: friendly explanation.
                // The sheet still opens from the kebab — never a dead entry.
                !loading && (pm == null ||
                    (if (mode == SoftwareManagerMode.INSTALL) pm?.installCmd else pm?.removeCmd) == null) -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(logBgColor)
                            .border(1.dp, strokeColor, RoundedCornerShape(14.dp))
                            .padding(14.dp)
                    ) {
                        Text(
                            text = when {
                                pm == null ->
                                    "This distro has no supported package manager."
                                mode == SoftwareManagerMode.INSTALL ->
                                    "This distro's package manager cannot install packages automatically."
                                else ->
                                    "This distro's package manager cannot remove packages automatically."
                            },
                            fontFamily = FontFamily.Default,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimaryColor
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "You can still manage packages by hand: open the Terminal " +
                                "tab, launch a shell for this environment and run its native " +
                                "package commands.",
                            fontFamily = FontFamily.Default,
                            fontSize = 12.sp,
                            color = textSecondaryColor,
                            lineHeight = 17.sp
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Close", fontFamily = FontFamily.Default)
                    }
                }

                cfg != null -> {
                    // ── Tile grid ─────────────────────────────────────────
                    val choices = if (mode == SoftwareManagerMode.INSTALL) {
                        installChoices
                    } else {
                        removeChoices
                    }
                    Text(
                        text = if (mode == SoftwareManagerMode.INSTALL) {
                            "AVAILABLE APPS"
                        } else {
                            "INSTALLED APPS"
                        },
                        fontFamily = FontFamily.Default,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        letterSpacing = 0.1.sp,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    if (choices.isEmpty()) {
                        Text(
                            text = if (mode == SoftwareManagerMode.INSTALL) {
                                "None of the built-in apps are packaged for this distro — " +
                                    "use the package-name field below."
                            } else {
                                "No apps recorded for this environment yet — you can still " +
                                    "type an installed package name below."
                            },
                            fontFamily = FontFamily.Default,
                            fontSize = 12.sp,
                            color = textSecondaryColor,
                            modifier = Modifier.padding(bottom = 12.dp)
                        )
                    } else {
                        // Non-lazy tile grid (SoftwareCard per cell): the sheet
                        // content scrolls as a whole, so no nested lazy grid.
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            choices.chunked(3).forEach { rowChoices ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    rowChoices.forEach { choice ->
                                        Box(modifier = Modifier.weight(1f)) {
                                            SoftwareCard(
                                                choice = choice,
                                                isSelected = choice.id in selectedIds,
                                                onClick = {
                                                    if (!batchRunning) {
                                                        selectedIds =
                                                            if (choice.id in selectedIds) {
                                                                selectedIds - choice.id
                                                            } else {
                                                                selectedIds + choice.id
                                                            }
                                                    }
                                                }
                                            )
                                        }
                                    }
                                    // Pad the trailing row so tiles stay full-width.
                                    repeat(3 - rowChoices.size) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    HorizontalDivider(
                        thickness = 1.dp,
                        color = dividerColor,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )

                    // ── SSH & services panel (visible once sshd is recorded) ─
                    if (GuestServices.sshdEnabled(cfg.software)) {
                        val sshUser = cfg.username.trim().ifEmpty { "OpenVM" }
                        val lanIp = remember { deviceLanIp() }
                        val sshCommand = lanIp?.let {
                            "ssh $sshUser@$it -p ${GuestServices.SSH_PORT}"
                        } ?: "ssh $sshUser@<phone-ip> -p ${GuestServices.SSH_PORT}"
                        val adbReverse = "adb reverse tcp:${GuestServices.SSH_PORT} tcp:${GuestServices.SSH_PORT}"
                        val usbCommand = "ssh $sshUser@127.0.0.1 -p ${GuestServices.SSH_PORT}"

                        // Probe the real daemon state once the card appears.
                        LaunchedEffect(containerId, cfg.software) { probeSshState() }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(logBgColor)
                                .border(1.dp, strokeColor, RoundedCornerShape(14.dp))
                                .padding(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "OpenSSH Server — service",
                                    fontFamily = FontFamily.Default,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textPrimaryColor,
                                    modifier = Modifier.weight(1f)
                                )
                                if (sshBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.width(16.dp).height(16.dp),
                                        strokeWidth = 2.dp,
                                        color = accentColor
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                val (stateLabel, stateColor) = when (sshdState) {
                                    true -> "RUNNING" to SuccessGreen
                                    false -> "STOPPED" to ErrorRed
                                    null -> "UNKNOWN" to textSecondaryColor
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(stateColor.copy(alpha = 0.16f))
                                        .border(1.dp, stateColor.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = stateLabel,
                                        fontFamily = MonoFamily,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = stateColor
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Listens on port ${GuestServices.SSH_PORT} and starts with " +
                                    "every session of this environment (terminal or desktop). " +
                                    "Log in with your environment password.",
                                fontFamily = FontFamily.Default,
                                fontSize = 12.sp,
                                color = textSecondaryColor,
                                lineHeight = 17.sp
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "FROM ANOTHER DEVICE ON THIS WI-FI",
                                fontFamily = MonoFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = textSecondaryColor,
                                letterSpacing = 0.4.sp
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = sshCommand,
                                    fontFamily = MonoFamily,
                                    fontSize = 12.sp,
                                    color = accentColor,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                OutlinedButton(
                                    onClick = { copyServiceCommand("ssh", sshCommand) },
                                    enabled = !sshBusy,
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                        horizontal = 10.dp, vertical = 2.dp
                                    ),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text(
                                        text = if (sshCopiedKey == "ssh") "Copied ✓" else "Copy",
                                        fontSize = 11.sp
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "FROM A PC OVER USB (ADB)",
                                fontFamily = MonoFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = textSecondaryColor,
                                letterSpacing = 0.4.sp
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = adbReverse,
                                    fontFamily = MonoFamily,
                                    fontSize = 12.sp,
                                    color = textPrimaryColor,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                OutlinedButton(
                                    onClick = { copyServiceCommand("adb", adbReverse) },
                                    enabled = !sshBusy,
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                        horizontal = 10.dp, vertical = 2.dp
                                    ),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text(
                                        text = if (sshCopiedKey == "adb") "Copied ✓" else "Copy",
                                        fontSize = 11.sp
                                    )
                                }
                            }
                            Text(
                                text = "then  $usbCommand",
                                fontFamily = MonoFamily,
                                fontSize = 12.sp,
                                color = textPrimaryColor,
                                lineHeight = 16.sp
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row {
                                if (sshdState == true) {
                                    OutlinedButton(
                                        onClick = { runSshAction(start = false) },
                                        enabled = !sshBusy && !batchRunning,
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                            horizontal = 14.dp, vertical = 4.dp
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(34.dp)
                                    ) {
                                        Text("Stop service", fontSize = 12.sp)
                                    }
                                } else {
                                    Button(
                                        onClick = { runSshAction(start = true) },
                                        enabled = !sshBusy && !batchRunning,
                                        shape = RoundedCornerShape(10.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = accentColor,
                                            contentColor = TextOnAccent
                                        ),
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                            horizontal = 14.dp, vertical = 4.dp
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(34.dp)
                                    ) {
                                        Text("Start service", fontSize = 12.sp)
                                    }
                                }
                            }
                            Text(
                                text = if (sshdState == false) {
                                    "Stopped services still autostart on the next session boot."
                                } else {
                                    "Uninstall via Remove software → OpenSSH Server."
                                },
                                fontFamily = FontFamily.Default,
                                fontSize = 10.sp,
                                color = textSecondaryColor,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                    }

                    // ── Free-text package names ───────────────────────────
                    Text(
                        text = "PACKAGE NAME",
                        fontFamily = FontFamily.Default,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        letterSpacing = 0.1.sp,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = freeTextInput,
                            onValueChange = { freeTextInput = it },
                            placeholder = {
                                Text(
                                    if (mode == SoftwareManagerMode.INSTALL) {
                                        "e.g. htop"
                                    } else {
                                        "installed package name"
                                    },
                                    fontFamily = MonoFamily,
                                    fontSize = 13.sp
                                )
                            },
                            textStyle = TextStyle(
                                fontFamily = MonoFamily,
                                fontSize = 13.sp,
                                color = textPrimaryColor
                            ),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                            shape = RoundedCornerShape(8.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = accentColor,
                                unfocusedBorderColor = strokeColor,
                                focusedTextColor = textPrimaryColor,
                                unfocusedTextColor = textPrimaryColor
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { addFreeTextPackage() },
                            enabled = !batchRunning && freeTextInput.isNotBlank()
                        ) {
                            Text("Add", fontFamily = FontFamily.Default)
                        }
                    }

                    if (extraNames.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Extra packages: " + extraNames.joinToString(", "),
                            fontFamily = MonoFamily,
                            fontSize = 11.sp,
                            color = textSecondaryColor,
                            lineHeight = 15.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // ── Primary CTA ───────────────────────────────────────
                    Button(
                        onClick = { runOperation() },
                        enabled = !batchRunning && selectionCount > 0,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accentColor,
                            contentColor = TextOnAccent,
                            disabledContainerColor = accentColor.copy(alpha = 0.4f),
                            disabledContentColor = TextOnAccent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                    ) {
                        Text(
                            text = ctaLabel,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Default
                        )
                    }
                    if (mode == SoftwareManagerMode.REMOVE) {
                        Text(
                            text = "Removal keeps your personal files in /home.",
                            fontFamily = FontFamily.Default,
                            fontSize = 11.sp,
                            color = textSecondaryColor,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }

                    // ── Batch progress (engine-driven) ───────────────────
                    if (activeOp != null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        if (activeOp.progress in 0f..1f) {
                            LinearProgressIndicator(
                                progress = { activeOp.progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp),
                                color = accentColor
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp),
                                color = accentColor
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (activeOp.phase == OperationPhase.QUEUED) {
                                    "Queued — waiting to start…"
                                } else {
                                    activeOp.detail.ifBlank { "Running…" }
                                },
                                fontFamily = FontFamily.Default,
                                fontSize = 12.sp,
                                color = textSecondaryColor,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = { OperationEngine.cancel(activeOp.id) },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    horizontal = 14.dp, vertical = 4.dp
                                ),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text("Cancel", fontSize = 12.sp)
                            }
                        }
                    }

                    // ── Guest log area (last ~5 lines visible) ────────────
                    if (batchRunning || displayLog.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        val logScroll = rememberScrollState()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(logBgColor)
                                .border(1.dp, strokeColor, RoundedCornerShape(14.dp))
                                .heightIn(min = 96.dp, max = 132.dp)
                                .verticalScroll(logScroll)
                                .padding(10.dp)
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
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
