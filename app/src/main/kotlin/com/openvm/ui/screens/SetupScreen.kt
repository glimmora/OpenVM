package com.openvm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.R
import com.openvm.ui.theme.Red
import com.openvm.ui.theme.SuccessGreen
import com.openvm.ui.theme.TextTerminal
import com.openvm.ui.theme.TextWhite
import com.openvm.ui.theme.Yellow
import com.openvm.ui.theme.rememberTerminalFontFamily
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.roundToInt

data class ChecklistItemState(
    val text: String,
    val color: Color
)

/** Near-bottom threshold (px) used to decide whether auto-scroll should stick. */
private const val AUTO_SCROLL_EDGE_PX = 48

/** Install stages shown on the setup timeline (I-04). */
enum class InstallStage(val label: String) {
    Prepare("Prepare"),
    Download("Download"),
    Verify("Verify"),
    Extract("Extract"),
    Configure("Configure"),
    Done("Done")
}

/**
 * Map a live progress/status message onto the timeline stage. Mirrors the
 * keyword mapping used by the legacy checklist (SetupChecklistSupport).
 */
internal fun resolveInstallStage(statusText: String): InstallStage {
    val s = statusText.lowercase()
    return when {
        s.contains("installation complete") ||
            s.contains("install complete") ||
            s.contains("complete. system ready") ||
            s.contains("successfully") -> InstallStage.Done
        s.contains("executing native setup") ||
            s.contains("configuring") ||
            s.contains("installing optional") ||
            s.contains("installing software") ||
            s.contains("finalizing") ||
            s.contains("installing container") -> InstallStage.Configure
        s.contains("extracting") -> InstallStage.Extract
        s.contains("verifying") || s.contains("image verified") -> InstallStage.Verify
        s.contains("downloading") || s.contains("fetching") -> InstallStage.Download
        else -> InstallStage.Prepare
    }
}

@Composable
fun SetupScreen(
    modifier: Modifier = Modifier,
    welcomeVisible: Boolean = false,
    stepDescriptionText: String = "",
    stepDescriptionVisible: Boolean = false,
    progress: Float = 0f,
    progressIndeterminate: Boolean = false,
    progressVisible: Boolean = false,
    progressStatusText: String = "",
    progressStatusVisible: Boolean = false,
    checklistVisible: Boolean = false,
    checklistItems: List<ChecklistItemState> = emptyList(),
    promptContent: @Composable (() -> Unit)? = null,
    metricsCardVisible: Boolean = false,
    installPath: String = "",
    storageStatus: String = "",
    onBackupClick: () -> Unit = {},
    onRestoreClick: () -> Unit = {},
    restoreSetupVisible: Boolean = false,
    onRestoreSetupClick: () -> Unit = {},
    logToggleText: String = "More Information ▼",
    onToggleLogsClick: () -> Unit = {},
    logCardVisible: Boolean = false,
    isLogFullscreen: Boolean = false,
    logText: String = "",
    onDownloadLogClick: () -> Unit = {},
    onFullscreenLogClick: () -> Unit = {},
    onCopyLogClick: () -> Unit = {}
) {
    val verticalScroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()
    // Stick to bottom by default; disable when the user scrolls up to read history.
    var stickToBottom by remember { mutableStateOf(true) }
    val monoFont = rememberTerminalFontFamily("jetbrains_mono")

    // Track whether the user is near the bottom (re-enable auto-scroll when they return).
    LaunchedEffect(verticalScroll) {
        snapshotFlow {
            val max = verticalScroll.maxValue
            max == 0 || verticalScroll.value >= max - AUTO_SCROLL_EDGE_PX
        }
            .distinctUntilChanged()
            .collect { atBottom ->
                stickToBottom = atBottom
            }
    }

    // Auto-scroll only when stuck to bottom — like a real terminal.
    LaunchedEffect(logText, stickToBottom) {
        if (stickToBottom) {
            // Wait a frame so maxValue reflects the new content height.
            verticalScroll.scrollTo(verticalScroll.maxValue.coerceAtLeast(0))
            // Second pass after layout settles (long curl lines can grow maxValue).
            verticalScroll.scrollTo(verticalScroll.maxValue.coerceAtLeast(0))
        }
    }

    val displayText = remember(logText) {
        parseStatusLog(logText)
    }

    // Stage timeline state (only meaningful while a task is in progress).
    val timelineVisible = progressVisible || progressStatusVisible || checklistVisible
    val stage = remember(progressStatusText, stepDescriptionText) {
        resolveInstallStage(
            progressStatusText.ifBlank { stepDescriptionText }
        )
    }
    val percent = if (progressIndeterminate) {
        -1
    } else {
        (progress.coerceIn(0f, 1f) * 100f).roundToInt()
    }
    // While a timeline is up the log starts collapsed behind a “View log”
    // toggle (active in release — FeatureGates.viewInstallLogs).
    var logExpanded by rememberSaveable { mutableStateOf(false) }
    val showLogCard = !timelineVisible || logExpanded

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp)
    ) {
        if (timelineVisible) {
            InstallStageTimeline(
                stage = stage,
                percent = percent,
                indeterminate = progressIndeterminate,
                statusText = progressStatusText
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = {
                    logExpanded = !logExpanded
                    if (logExpanded) {
                        onToggleLogsClick()
                    }
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
            ) {
                Text(
                    text = if (logExpanded) "Hide log ▲" else "View log ▼",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Default
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        // Bootstrap wizard prompt (installation mode / distro / desktop /
        // user account / …): the native prompt UI lives in promptContainer —
        // host it ABOVE the log card so the question and its inputs are
        // always visible. Empty container renders zero-height. imePadding
        // keeps the username/password fields above the soft keyboard.
        promptContent?.let { content ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
            ) {
                content()
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        if (showLogCard) {
        Card(
            modifier = modifier
                .weight(1f)
                .fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Install logs",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 8.dp)
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        IconButton(
                            onClick = onDownloadLogClick,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_download),
                                contentDescription = "Download Log",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = onCopyLogClick,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_copy),
                                contentDescription = "Copy Log",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // Terminal-style log: monospace, no wrap, 2D scroll (vertical + horizontal).
                SelectionContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(verticalScroll)
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.horizontalScroll(horizontalScroll)
                        ) {
                            Text(
                                text = displayText,
                                fontSize = 12.sp,
                                fontFamily = monoFont,
                                lineHeight = 16.sp,
                                softWrap = false,
                                overflow = TextOverflow.Visible,
                                // Keep long curl/wget columns on one line; scroll sideways to read.
                                maxLines = Int.MAX_VALUE
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

/**
 * Prepare → Download → Verify → Extract → Configure → Done timeline with a
 * download percentage and the live status line (I-04). Active in release
 * builds too — FeatureGates.viewInstallLogs is always true now.
 */
@Composable
private fun InstallStageTimeline(
    stage: InstallStage,
    percent: Int,
    indeterminate: Boolean,
    statusText: String
) {
    val stages = InstallStage.entries
    val activeIndex = stages.indexOf(stage)
    val accent = MaterialTheme.colorScheme.primary
    val doneColor = SuccessGreen
    val pendingColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Installing environment",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Default,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = when {
                        stage == InstallStage.Done -> "Complete"
                        indeterminate -> "Working…"
                        percent >= 0 -> "$percent%"
                        else -> "Working…"
                    },
                    color = if (stage == InstallStage.Done) doneColor else accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Default
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Stage timeline
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                stages.forEachIndexed { index, s ->
                    val isDone = index < activeIndex || stage == InstallStage.Done
                    val isActive = index == activeIndex && stage != InstallStage.Done
                    val color = when {
                        isDone -> doneColor
                        isActive -> accent
                        else -> pendingColor
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(color.copy(alpha = if (isDone || isActive) 0.18f else 0.10f))
                                .padding(4.dp)
                                .clip(CircleShape)
                                .background(color),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isDone) {
                                Text(
                                    text = "✓",
                                    color = TextWhite,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = s.label,
                            color = if (isActive) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 10.sp,
                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Default
                        )
                    }
                    if (index < stages.lastIndex) {
                        Spacer(modifier = Modifier.width(10.dp))
                        Box(
                            modifier = Modifier
                                .width(26.dp)
                                .height(2.dp)
                                .background(if (isDone) doneColor else pendingColor)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                }
            }

            if (statusText.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = statusText.substringBefore(" | Storage:"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Default,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Safe to leave — the install continues in the background.",
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                fontSize = 11.sp,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Default
            )
        }
    }
}

/**
 * Strip ANSI CSI/OSC sequences and CR progress rewrites, then apply simple
 * terminal-style color coding (error red, warning yellow, default light gray).
 */
private fun parseStatusLog(text: String): AnnotatedString {
    if (text.isEmpty()) return AnnotatedString("")

    val cleaned = stripAnsiAndControl(text)
    // Drop empty trailing noise; keep blank lines that separate sections.
    val lines = cleaned.split("\n")

    return buildAnnotatedString {
        for ((i, rawLine) in lines.withIndex()) {
            if (i > 0) append("\n")
            // Last segment of a \r-updated progress line wins (curl/wget in-place).
            val line = rawLine.substringAfterLast('\r')

            val color = when {
                isErrorLine(line) -> Red
                isWarningLine(line) -> Yellow
                isSuccessLine(line) -> SuccessGreen // soft green for ✓ success
                else -> TextTerminal // light gray like the container terminal
            }

            withStyle(SpanStyle(color = color)) {
                append(line)
            }
        }
    }
}

/** Remove ANSI escape sequences and other control noise that breaks layout. */
private fun stripAnsiAndControl(text: String): String {
    var s = text
    // CSI sequences: ESC [ ... letter  (colors, cursor, erase, etc.)
    s = s.replace(Regex("\u001B\\[[0-9;?]*[A-Za-z]"), "")
    // OSC sequences: ESC ] ... BEL or ST
    s = s.replace(Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)"), "")
    // Other incomplete ESC sequences
    s = s.replace(Regex("\u001B."), "")
    // Backspace pairs (rare in package managers)
    s = s.replace(Regex(".\u0008"), "")
    // Strip remaining lone ESC / BEL / null
    s = s.replace("\u001B", "")
        .replace("\u0007", "")
        .replace("\u0000", "")
    return s
}

private fun isErrorLine(line: String): Boolean {
    val lower = line.lowercase()
    return lower.contains("error") ||
        lower.contains("fail") ||
        lower.contains("failure") ||
        lower.contains("fatal") ||
        lower.contains("exception") ||
        lower.contains("timed out") ||
        lower.contains("timeout") ||
        lower.contains("connection refused") ||
        lower.contains("killed") ||
        lower.contains("abort") ||
        line.contains("✗") ||
        line.trimStart().startsWith("!") ||
        // timestamped "! message"
        Regex("""^\[\d{2}:\d{2}:\d{2}\]\s*!""").containsMatchIn(line)
}

private fun isWarningLine(line: String): Boolean {
    val lower = line.lowercase()
    return lower.contains("warning") ||
        lower.contains("warn:") ||
        lower.contains("warn ") ||
        line.contains("⚠")
}

private fun isSuccessLine(line: String): Boolean {
    return line.contains("✓") ||
        line.lowercase().contains("complete") && line.lowercase().contains("ready")
}
