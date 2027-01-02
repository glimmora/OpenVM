package com.openvm.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalView
import com.openvm.ui.utils.performClickHaptic
import com.openvm.R
import com.openvm.ContainerConfig
import com.openvm.FeatureGates
import com.openvm.LOW_RAM_WARN_MB
import com.openvm.ui.theme.*

data class ContainerCardStats(
    val storageUsedMB: Int,
    val storageTotalMB: Int,
    val ramUsedMB: Int,
    val ramTotalMB: Int,
    val systemUsedStorageMB: Int,
    val systemUsedRamMB: Int,
    /** Recent RAM samples (MB) for the in-card timeseries while a session is live. */
    val ramHistoryMB: List<Int> = emptyList()
)

/** Max points kept for the card RAM sparkline (~2 min at 3s poll). */
internal const val RAM_HISTORY_MAX_POINTS = 40

/**
 * Append a live RAM sample, or clear history when the session is idle (sample ≤ 0).
 */
internal fun appendRamHistorySample(
    history: List<Int>,
    sampleMb: Int,
    maxPoints: Int = RAM_HISTORY_MAX_POINTS
): List<Int> {
    if (sampleMb <= 0) return emptyList()
    val capped = maxPoints.coerceAtLeast(1)
    return (history + sampleMb).takeLast(capped)
}

/** Compact size for card subtitle, e.g. "1.5GB" / "512MB" (at most one decimal). */
internal fun formatStorageUsedCompact(sizeMB: Int): String {
    if (sizeMB < 0) return "0MB"
    if (sizeMB < 1024) return "${sizeMB}MB"
    val sizeGB = sizeMB / 1024.0
    val formatted = String.format(java.util.Locale.US, "%.1f", sizeGB)
    val trimmed = if (formatted.endsWith(".0")) formatted.dropLast(2) else formatted
    return "${trimmed}GB"
}

/** Distro brand accent used for the console-row edge strip. */
/** Brand icon for any catalog distro id (falls back to the OpenVM mark). */
internal fun distroIconResFor(distro: String): Int =
    com.openvm.ui.sheets.distros.firstOrNull { it.id == distro }?.iconRes ?: R.drawable.ic_openvm

internal fun distroAccentFor(distro: String, fallback: Color): Color = when (distro) {
    "alpine" -> DistroAlpine
    "archlinux" -> DistroArch
    "debian" -> DistroDebian
    "ubuntu" -> DistroUbuntu
    "kali" -> DistroKali
    "fedora" -> DistroFedora
    "opensuse", "opensuse-tumbleweed" -> DistroOpenSuse
    "void" -> DistroVoid
    "artix" -> DistroArtix
    "manjaro" -> DistroManjaro
    "omarchy" -> DistroOmarchy
    "rocky" -> DistroRocky
    "alma" -> DistroAlma
    "parrot" -> DistroParrot
    "gentoo" -> DistroGentoo
    else -> fallback
}

@Composable
fun ContainerCard(
    container: ContainerConfig,
    isInstalling: Boolean,
    isActive: Boolean,
    isGuiActive: Boolean,
    isShellActive: Boolean,
    installProgressMessage: String,
    installProgressPercent: Int,
    stats: ContainerCardStats?,
    accentColor: Color,
    isDarkTheme: Boolean,
    onLaunchGui: () -> Unit,
    onLaunchShell: () -> Unit,
    onInstall: () -> Unit,
    onSettings: () -> Unit,
    onViewLogs: () -> Unit = {},
    onTerminate: () -> Unit,
    onAbortInstall: () -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val mutedAccent = accentColor.copy(alpha = 0.78f)
    val secondaryTextColor = if (isDarkTheme) TextSecondary else TextLightSecondary
    val statusText: String
    val statusColor: Color
    when {
        isInstalling -> {
            statusText = "Installing"
            statusColor = InstallBlue
        }
        container.isInstalled && isActive && isGuiActive -> {
            statusText = "Desktop running"
            statusColor = mutedAccent
        }
        container.isInstalled && isActive && isShellActive -> {
            statusText = "Terminal running"
            statusColor = mutedAccent
        }
        container.isInstalled -> {
            statusText = "Ready"
            statusColor = mutedAccent
        }
        else -> {
            statusText = "Pending"
            statusColor = Yellow
        }
    }
    // Single source of truth: the 41-distro catalog list — so containers
    // restored from backups of long-tail distros (nixos, centos, guix, …)
    // keep their real branding instead of the Alpine fallback.
    val distroIconRes = distroIconResFor(container.distro)

    val sessionLive = isActive && (isGuiActive || isShellActive) && !isInstalling
    val activeBorder = if (sessionLive) {
        BorderStroke(1.5.dp, mutedAccent.copy(alpha = 0.75f))
    } else {
        null
    }
    val distroAccent = distroAccentFor(container.distro, mutedAccent)

    val logsFromCard = FeatureGates.installLogsVisible()
    // Kebab overflow-menu state (header; shown once the environment is installed).
    var cardMenuExpanded by remember { mutableStateOf(false) }
    Card(
        // During install (debug only): open live logs. Release: no-op while installing.
        // Otherwise open container settings.
        onClick = {
            when {
                isInstalling && logsFromCard -> onViewLogs()
                !isInstalling -> onSettings()
            }
        },
        enabled = true,
        shape = RoundedCornerShape(18.dp),
        border = activeBorder,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        // Spacing between cards is owned by the parent grid/list.
        // Size changes (install → ready, stats arriving, session going live) glide
        // instead of popping, so the grid never jumps under the thumb.
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = tween(260))
            .semantics {
                contentDescription = buildString {
                    append(container.name)
                    append(". ")
                    append(statusText)
                    when {
                        isInstalling && logsFromCard -> append(". Tap for install logs")
                        !isInstalling -> append(". Tap for settings")
                    }
                }
            }
    ) {
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            // Console-row edge strip: distro brand accent down the left side.
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(distroAccent.copy(alpha = 0.85f))
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(16.dp)
            ) {
                // Header: distro icon + name; kebab at top-right, Stop beside it
                // while a desktop/terminal session is live.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = if (isInstalling || (container.isInstalled && stats != null)) 12.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val iconBg = if (isDarkTheme) IconBgDark else DividerLight
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(iconBg)
                            .border(1.dp, distroAccent.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(id = distroIconRes),
                            contentDescription = null,
                            // Slightly larger than before so marks (esp. Kali dragon) read clearly.
                            modifier = Modifier.size(34.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(16.dp))

                    Column(
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = container.name,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = DisplayFamily,
                            letterSpacing = 0.2.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        // Username · distro · DE under the title (e.g. openvm · Debian · XFCE4).
                        val subtitle = when {
                            isInstalling -> "Installing…"
                            !container.isInstalled -> "Not installed"
                            else -> {
                                val deText = if (container.de.lowercase() == "none" || container.de.isEmpty()) {
                                    "PRoot"
                                } else {
                                    container.de.uppercase()
                                }
                                val distroText = when (container.distro.lowercase()) {
                                    "alpine" -> "Alpine"
                                    "archlinux" -> "Arch"
                                    "debian" -> "Debian"
                                    "ubuntu" -> "Ubuntu"
                                    "kali" -> "Kali"
                                    else -> container.distro.replaceFirstChar {
                                        if (it.isLowerCase()) it.titlecase() else it.toString()
                                    }
                                }
                                "${container.username}  •  $distroText  •  $deText"
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            // Status LED: small rounded dot that glows with the status color.
                            val ledColor by animateColorAsState(
                                targetValue = statusColor,
                                animationSpec = tween(300),
                                label = "statusLedColor"
                            )
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(ledColor, RoundedCornerShape(50))
                            )
                            Spacer(modifier = Modifier.width(7.dp))
                            Text(
                                text = subtitle,
                                color = secondaryTextColor,
                                fontSize = 12.sp,
                                fontFamily = MonoFamily,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Kebab overflow menu — top-right whenever the environment is
                    // ready. Terminal, software, accounts, diagnostics, clone,
                    // settings and delete live here; desktop launch stays the single
                    // full-width primary below (one-tap main affordance).
                    AnimatedVisibility(
                        visible = container.isInstalled && !isInstalling,
                        enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.85f, animationSpec = tween(180)),
                        exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.85f, animationSpec = tween(120))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isDarkTheme) IconBgDark else DividerLight)
                                    .border(
                                        1.dp,
                                        secondaryTextColor.copy(alpha = 0.35f),
                                        RoundedCornerShape(10.dp)
                                    )
                                    .semantics { contentDescription = "More actions for ${container.name}" }
                                    .clickable {
                                        view.performClickHaptic()
                                        cardMenuExpanded = true
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = null,
                                    tint = secondaryTextColor,
                                    modifier = Modifier.size(22.dp)
                                )
                                ContainerCardOverflowMenu(
                                    container = container,
                                    expanded = cardMenuExpanded,
                                    shellSessionLive = isActive && isShellActive,
                                    onDismiss = { cardMenuExpanded = false },
                                    onLaunchShell = onLaunchShell,
                                    onSettings = onSettings
                                )
                            }
                        }
                    }

                    // Stop — top right of the card while desktop/terminal is live.
                    AnimatedVisibility(
                        visible = sessionLive,
                        enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.85f, animationSpec = tween(180)),
                        exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.85f, animationSpec = tween(120))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(RedAlpha15)
                                    .border(1.dp, Red.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                                    .semantics { contentDescription = "Stop session" }
                                    .clickable {
                                        view.performClickHaptic()
                                        onTerminate()
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Stop,
                                    contentDescription = null,
                                    tint = Red,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                    AnimatedVisibility(
                        visible = !container.isInstalled && !isInstalling,
                        enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.9f, animationSpec = tween(180)),
                        exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.9f, animationSpec = tween(120))
                    ) {
                        // Pending chip only when not yet installed.
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(statusColor.copy(alpha = 0.12f))
                                    .border(1.dp, statusColor.copy(alpha = 0.22f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = statusText,
                                    color = statusColor,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFamily = MonoFamily,
                                    letterSpacing = 0.25.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Storage utilisation (installed, not installing)
                if (container.isInstalled && !isInstalling && stats != null) {
                    val storageTotal = maxOf(1, stats.storageTotalMB)
                    val storageFree = maxOf(0, storageTotal - stats.systemUsedStorageMB)
                    val deviceExistingStorage = maxOf(0, stats.systemUsedStorageMB - stats.storageUsedMB)
                    val systemStorageProgress = deviceExistingStorage.toFloat() / storageTotal.toFloat()
                    val containerStorageProgress = stats.storageUsedMB.toFloat() / storageTotal.toFloat()

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = if (sessionLive) 10.dp else 12.dp)
                    ) {
                        Text(
                            text = buildString {
                                append("Used ${formatStorageUsedCompact(stats.storageUsedMB)}")
                                append("  ·  Free ${formatStorageUsedCompact(storageFree)}")
                                append("  ·  Total ${formatStorageUsedCompact(storageTotal)}")
                            },
                            color = if (isDarkTheme) TextWhite else TextLightPrimary,
                            fontSize = 11.sp,
                            fontFamily = MonoFamily,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        DualProgressBar(
                            systemProgress = systemStorageProgress,
                            containerProgress = containerStorageProgress,
                            systemColor = DeviceProgressGray,
                            containerColor = mutedAccent,
                            isDarkTheme = isDarkTheme
                        )
                    }
                } else if (container.isInstalled && !isInstalling) {
                    // Storage figures are still being measured — hold the exact layout
                    // with a soft shimmer so the card never pops when they land.
                    StorageSkeleton(
                        isDarkTheme = isDarkTheme,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = if (sessionLive) 10.dp else 12.dp)
                    )
                }

                // Live session: RAM timeseries (same card background; label top-left).
                if (sessionLive && stats != null) {
                    val freeRamMb = if (stats.ramTotalMB > 0) {
                        (stats.ramTotalMB - stats.systemUsedRamMB).coerceAtLeast(0)
                    } else {
                        -1
                    }
                    // Match low-RAM pill: amber warning when free ≤ 500 MB.
                    val graphColor = if (freeRamMb in 0..LOW_RAM_WARN_MB) {
                        Yellow
                    } else {
                        mutedAccent
                    }
                    RamUsageTimeseries(
                        samplesMb = stats.ramHistoryMB.ifEmpty {
                            if (stats.ramUsedMB > 0) listOf(stats.ramUsedMB) else emptyList()
                        },
                        currentMb = stats.ramUsedMB,
                        freeMb = freeRamMb,
                        accentColor = graphColor,
                        isDarkTheme = isDarkTheme,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                    )
                }

                // Installation progress section
                if (isInstalling) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                    ) {
                        val progressFraction = if (installProgressPercent in 0..100) {
                            installProgressPercent / 100f
                        } else {
                            0f
                        }
                        // Status below the bar: phase + download size in MB only.
                        // Percent is shown solely above the progress bar (never duplicated here).
                        val statusLabel = installProgressMessage
                            .ifBlank { "Preparing..." }
                            .substringBefore(" - Storage:")
                            .substringBefore(" | Storage:")
                            .let { label ->
                                // Defensive: drop any leftover "N%" the service may still embed.
                                label
                                    .replace(Regex(""":\s*\d+%\s*·\s*"""), ": ")
                                    .replace(Regex(""":\s*\d+%\s*$"""), "")
                                    .replace(Regex("""\s+\d+%\s*·\s*"""), " ")
                                    .replace(Regex("""\s+\d+%\s*$"""), "")
                                    .trim()
                                    .trimEnd(':', ' ', '·')
                                    .trim()
                                    .ifBlank { "Preparing..." }
                            }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "INSTALLING",
                                color = secondaryTextColor,
                                fontSize = 11.sp,
                                fontFamily = MonoFamily,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.35.sp
                            )
                            Text(
                                text = if (installProgressPercent in 0..100) {
                                    "$installProgressPercent%"
                                } else {
                                    "…"
                                },
                                color = if (isDarkTheme) TextWhite else TextLightPrimary,
                                fontSize = 12.sp,
                                fontFamily = MonoFamily,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        DualProgressBar(
                            systemProgress = 0f,
                            containerProgress = progressFraction,
                            systemColor = DeviceProgressGray,
                            containerColor = mutedAccent,
                            isDarkTheme = isDarkTheme
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        Text(
                            text = statusLabel,
                            color = secondaryTextColor,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Default,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Safe to leave — install continues in the background.",
                            color = secondaryTextColor.copy(alpha = 0.9f),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Default,
                            lineHeight = 14.sp,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        OutlinedButton(
                            onClick = {
                                view.performClickHaptic()
                                onAbortInstall()
                            },
                            border = BorderStroke(1.dp, if (isDarkTheme) TrackColor else DividerLight),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = Color.Transparent,
                                contentColor = if (isDarkTheme) TextWhite else TextLightPrimary
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .semantics { contentDescription = "Abort installation" },
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text(
                                text = "Abort installation",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = DisplayFamily
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // Action Buttons or Install Button
                if (container.isInstalled && !isInstalling) {
                    // Terminal moved into the header kebab — desktop launch is the
                    // one-tap primary affordance, full width like "Start installation".
                    val guiLabel = when {
                        isActive && isGuiActive -> "Resume desktop"
                        else -> "Launch desktop"
                    }
                    Button(
                        onClick = {
                            view.performClickHaptic()
                            onLaunchGui()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = mutedAccent,
                            contentColor = TextOnAccent
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .semantics { contentDescription = guiLabel },
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Text(
                            text = guiLabel,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = DisplayFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else if (!container.isInstalled && !isInstalling) {
                    Button(
                        onClick = {
                            view.performClickHaptic()
                            onInstall()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accentColor,
                            contentColor = TextOnAccent
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .semantics { contentDescription = "Start installation" },
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Text(
                            text = "Start installation",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = DisplayFamily
                        )
                    }
                }
            }
        }
    }
}

/**
 * Kebab overflow menu for an installed environment card. "Open terminal"
 * and "Settings" ride the card's direct callbacks; the management entries
 * (software, accounts, diagnostics, clone, delete) resolve from
 * [LocalContainerCardActions] and hide entirely while it is null —
 * no dead menu items.
 */
@Composable
private fun ContainerCardOverflowMenu(
    container: ContainerConfig,
    expanded: Boolean,
    shellSessionLive: Boolean,
    onDismiss: () -> Unit,
    onLaunchShell: () -> Unit,
    onSettings: () -> Unit
) {
    val view = LocalView.current
    val cardActions = LocalContainerCardActions.current
    val shellLabel = if (shellSessionLive) "Resume terminal" else "Open terminal"

    // Haptic + close + run, matching the terminal-tab dropdown behaviour.
    fun select(action: () -> Unit) {
        view.performClickHaptic()
        onDismiss()
        action()
    }

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(14.dp)
    ) {
        DropdownMenuItem(
            text = { Text(shellLabel) },
            onClick = { select(onLaunchShell) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Terminal,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        )
        if (cardActions != null && container.isInstalled) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            DropdownMenuItem(
                text = { Text("Install software") },
                onClick = { select { cardActions.onInstallSoftware(container) } },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
            DropdownMenuItem(
                text = { Text("Remove software") },
                onClick = { select { cardActions.onRemoveSoftware(container) } },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
            DropdownMenuItem(
                text = { Text("Desktop") },
                onClick = { select { cardActions.onDesktop(container) } },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.DesktopWindows,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
            DropdownMenuItem(
                text = { Text("Accounts") },
                onClick = { select { cardActions.onAccount(container) } },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.ManageAccounts,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
            DropdownMenuItem(
                text = { Text("Diagnostics") },
                onClick = { select { cardActions.onDiagnostics(container) } },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Build,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
            DropdownMenuItem(
                text = { Text("Clone") },
                onClick = { select { cardActions.onClone(container) } },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
            DropdownMenuItem(
                text = { Text("Export to file (.ovbk)") },
                onClick = { select { cardActions.onExport(container) } },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.UploadFile,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
        }
        DropdownMenuItem(
            text = { Text("Settings") },
            onClick = { select(onSettings) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        )
        if (cardActions != null) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            DropdownMenuItem(
                text = { Text("Delete", color = Red) },
                onClick = { select { cardActions.onDelete(container) } },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = null,
                        tint = Red,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
        }
    }
}

@Composable
private fun RamUsageTimeseries(
    samplesMb: List<Int>,
    currentMb: Int,
    freeMb: Int,
    accentColor: Color,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier
) {
    val displayMb = when {
        currentMb > 0 -> currentMb
        samplesMb.isNotEmpty() -> samplesMb.last()
        else -> 0
    }
    val plotSamples = when {
        samplesMb.size >= 2 -> samplesMb
        samplesMb.size == 1 -> listOf(samplesMb[0], samplesMb[0])
        displayMb > 0 -> listOf(displayMb, displayMb)
        else -> emptyList()
    }
    val labelColor = if (isDarkTheme) TextWhite else TextLightPrimary
    val usagePart = if (displayMb > 0) {
        "RAM usage ${formatStorageUsedCompact(displayMb)}"
    } else {
        "RAM usage —"
    }
    val freePart = if (freeMb >= 0) {
        "Free ${formatStorageUsedCompact(freeMb)}"
    } else {
        null
    }
    val ramLabel = if (freePart != null) "$usagePart  ·  $freePart" else usagePart

    // Flat on the card surface — no separate panel background.
    // Label sits top-left inside the graph bounds so it reads with the sparkline.
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
    ) {
        if (plotSamples.isNotEmpty()) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    // Leave room under the label so the line stays readable.
                    .padding(top = 22.dp)
            ) {
                val maxY = (plotSamples.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()
                val scaleMax = maxY * 1.12f
                val yRange = scaleMax.coerceAtLeast(1f)
                val n = plotSamples.size
                val stepX = if (n <= 1) 0f else size.width / (n - 1).toFloat()

                fun pointAt(i: Int): Offset {
                    val x = i * stepX
                    val ratio = (plotSamples[i] / yRange).coerceIn(0f, 1f)
                    val y = size.height * (1f - ratio)
                    return Offset(x, y)
                }

                val linePath = Path()
                val fillPath = Path()
                for (i in plotSamples.indices) {
                    val p = pointAt(i)
                    if (i == 0) {
                        linePath.moveTo(p.x, p.y)
                        fillPath.moveTo(p.x, size.height)
                        fillPath.lineTo(p.x, p.y)
                    } else {
                        linePath.lineTo(p.x, p.y)
                        fillPath.lineTo(p.x, p.y)
                    }
                }
                fillPath.lineTo(size.width, size.height)
                fillPath.close()

                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            accentColor.copy(alpha = if (isDarkTheme) 0.22f else 0.16f),
                            accentColor.copy(alpha = 0.0f)
                        )
                    )
                )
                drawPath(
                    path = linePath,
                    color = accentColor.copy(alpha = 0.95f),
                    style = Stroke(
                        width = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
                val last = pointAt(plotSamples.lastIndex)
                drawCircle(
                    color = accentColor,
                    radius = 3.5.dp.toPx(),
                    center = last
                )
                drawCircle(
                    color = Color.White.copy(alpha = if (isDarkTheme) 0.9f else 1f),
                    radius = 1.6.dp.toPx(),
                    center = last
                )
            }
        }

        Text(
            text = ramLabel,
            color = labelColor,
            fontSize = 11.sp,
            fontFamily = MonoFamily,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.TopStart)
                .semantics {
                    contentDescription = ramLabel
                }
        )
    }
}

@Composable
private fun DualProgressBar(
    systemProgress: Float,
    containerProgress: Float,
    systemColor: Color,
    containerColor: Color,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier
) {
    val trackColor = if (isDarkTheme) TrackColor else DividerLight
    val systemFillColor = if (isDarkTheme) systemColor else systemColor.copy(alpha = 0.35f)
    val containerFillColor = if (isDarkTheme) containerColor else containerColor.copy(alpha = 0.5f)
    val barHeight = 12.dp
    // Fully rounded bar ends (half the bar height) — matches the rounded chassis.
    val barCorner = 6.dp

    // Fill widths glide instead of stepping, so install/storage ticks read as motion.
    val animatedSystem by animateFloatAsState(
        targetValue = systemProgress.coerceIn(0f, 1f),
        animationSpec = tween(300),
        label = "systemBarProgress"
    )
    val animatedContainer by animateFloatAsState(
        targetValue = containerProgress.coerceIn(0f, 1f),
        animationSpec = tween(300),
        label = "containerBarProgress"
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(16.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val width = maxWidth
        // Track (empty background) — rounded to match the console chassis.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(barHeight)
                .background(trackColor, shape = RoundedCornerShape(barCorner))
        )
        // System usage (grey) - drawn first as base layer
        if (animatedSystem > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedSystem)
                    .height(barHeight)
                    .background(systemFillColor, shape = RoundedCornerShape(barCorner))
            )
        }
        // Container usage (accent) - drawn on top
        if (animatedContainer > 0f) {
            val systemWidth = width * animatedSystem
            val containerWidth = width * animatedContainer
            Box(
                modifier = Modifier
                    .offset(x = systemWidth)
                    .width(containerWidth)
                    .height(barHeight)
                    .background(containerFillColor, shape = RoundedCornerShape(barCorner))
            )
        }
    }
}

/**
 * Placeholder for the storage readout while the async measurement is in flight.
 * Mirrors the final label + bar footprint (same heights, same radii) so the real
 * content lands without a layout jump, with a slow shimmer sweep instead of text.
 */
@Composable
private fun StorageSkeleton(
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier
) {
    val base = if (isDarkTheme) TrackColor else DividerLight
    // Sweep towards a lighter tint of the track so the shimmer reads as a highlight
    // in both themes (dark surfaces need a subtle lift, light ones a stronger one).
    val highlight = lerp(base, Color.White, if (isDarkTheme) 0.14f else 0.65f)
    val shimmer = rememberInfiniteTransition(label = "storageSkeleton")
    val sweep by shimmer.animateFloat(
        initialValue = -1f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = LinearEasing)
        ),
        label = "storageSkeletonSweep"
    )
    val brush = Brush.linearGradient(
        colors = listOf(base, highlight, base),
        start = Offset(sweep * 600f, 0f),
        end = Offset((sweep + 1f) * 600f, 80f)
    )

    Column(modifier = modifier) {
        // Label line — same height as the mono storage readout it stands in for.
        Box(
            modifier = Modifier
                .fillMaxWidth(0.62f)
                .height(15.dp)
                .background(brush, RoundedCornerShape(6.dp))
        )
        Spacer(modifier = Modifier.height(4.dp))
        // Bar row — 16dp slot with the 12dp track centered, like DualProgressBar.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(16.dp)
                .padding(vertical = 2.dp)
                .background(brush, RoundedCornerShape(6.dp))
        )
    }
}
