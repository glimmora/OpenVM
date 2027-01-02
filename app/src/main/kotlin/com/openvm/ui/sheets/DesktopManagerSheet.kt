package com.openvm.ui.sheets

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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import com.openvm.ContainerConfig
import com.openvm.ContainerManager
import com.openvm.DesktopOps
import com.openvm.DesktopPackageManager
import com.openvm.MainActivity
import com.openvm.SoftwareOperationResult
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep only the tail of the guest log so long package runs stay cheap. */
private const val MAX_LOG_LINES = 240

/**
 * Kebab "Desktop" sheet — Change / Install / Remove desktop environments on
 * an installed environment:
 *  - [DesktopOps.use] switches the session desktop (takes effect on the next
 *    desktop start — GuiRootfsPrep regenerates openvm-launch for the new DE);
 *  - [DesktopOps.install] installs the DE packages through the distro's
 *    package manager and makes it active;
 *  - [DesktopOps.remove] uninstalls a non-active desktop's packages.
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
                if (busy) {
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
                                            enabled = !busy,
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
                                                run("Removing ${option.name}…") {
                                                    ops.remove(containerId, option.id) { appendLog(it) }
                                                }
                                            },
                                            enabled = !busy,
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
                                            run("Installing ${option.name}…") {
                                                ops.install(containerId, option.id) { appendLog(it) }
                                            }
                                        },
                                        enabled = !busy,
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

                    // ── Guest log area ────────────────────────────────────
                    if (busy || logLines.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        val logScroll = rememberScrollState()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(logBgColor)
                                .border(1.dp, strokeColor, RoundedCornerShape(14.dp))
                                .heightIn(min = 72.dp, max = 120.dp)
                                .verticalScroll(logScroll)
                                .padding(10.dp)
                        ) {
                            logLines.forEach { line ->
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
                        LaunchedEffect(logLines.size) {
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

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
