package com.openvm.ui.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.preference.PreferenceManager
import com.openvm.ops.OperationEngine
import com.openvm.ops.OperationPhase
import com.openvm.ops.OperationServiceController
import com.openvm.ops.TrackedOperation
import com.openvm.ui.components.operationKindIcon
import com.openvm.ui.components.rememberContainerDisplayNames
import com.openvm.ui.components.shortContainerLabel
import com.openvm.ui.theme.BackgroundDark
import com.openvm.ui.theme.BackgroundDarker
import com.openvm.ui.theme.BackgroundLight
import com.openvm.ui.theme.DEFAULT_ACCENT_HEX
import com.openvm.ui.theme.DisplayFamily
import com.openvm.ui.theme.DividerDark
import com.openvm.ui.theme.DividerLight
import com.openvm.ui.theme.ErrorRed
import com.openvm.ui.theme.MonoFamily
import com.openvm.ui.theme.StrokeDark
import com.openvm.ui.theme.SuccessGreen
import com.openvm.ui.theme.SurfaceElevated
import com.openvm.ui.theme.SurfaceLightElevated
import com.openvm.ui.theme.TextLightPrimary
import com.openvm.ui.theme.TextLightSecondary
import com.openvm.ui.theme.TextOnAccent
import com.openvm.ui.theme.TextPrimary
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.theme.Yellow
import kotlinx.coroutines.delay

/** Log lines shown per operation row in this sheet. */
private const val SHEET_LOG_LINES = 30

/** Live-log refresh interval while an operation is active. */
private const val LOG_REFRESH_MS = 400L

/** Badge color for one phase, mapped onto the existing status tokens. */
private fun phaseColor(phase: OperationPhase, accent: Color, muted: Color): Color = when (phase) {
    OperationPhase.RUNNING -> accent
    OperationPhase.QUEUED -> Yellow
    OperationPhase.COMPLETED -> SuccessGreen
    OperationPhase.FAILED -> ErrorRed
    OperationPhase.CANCELLED, OperationPhase.INTERRUPTED -> muted
}

/** Badge text: phase name, with a percent suffix once a run can estimate. */
private fun phaseBadgeText(op: TrackedOperation): String =
    if (op.phase == OperationPhase.RUNNING && op.progress >= 0f) {
        "RUNNING ${(op.progress.coerceIn(0f, 1f) * 100).toInt()}%"
    } else {
        op.phase.name
    }

/**
 * Full background-operations sheet (home card "View all"): every tracked
 * operation newest-first with phase badge, attempt count, live progress,
 * expandable guest log and per-row Cancel / Retry / Dismiss actions. The
 * sheet is a pure view over [OperationEngine] — batches keep running while
 * it is open and survive it being dismissed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackgroundOpsSheet(
    onDismiss: () -> Unit,
    isDarkTheme: Boolean
) {
    val context = LocalContext.current
    val ops by OperationEngine.operations.collectAsState()

    val textPrimaryColor = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondaryColor = if (isDarkTheme) TextSecondary else TextLightSecondary
    val dividerColor = if (isDarkTheme) DividerDark else DividerLight
    val backgroundSheetColor = if (isDarkTheme) BackgroundDark else BackgroundLight
    val strokeColor = if (isDarkTheme) StrokeDark else DividerLight
    val rowBgColor = if (isDarkTheme) SurfaceElevated else SurfaceLightElevated
    val logBgColor = if (isDarkTheme) BackgroundDarker else SurfaceLightElevated

    val accentColor = remember {
        val hex = try {
            PreferenceManager.getDefaultSharedPreferences(context)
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

    val containerNames = rememberContainerDisplayNames(ops)
    val finishedOps = ops.filter { it.finished }

    // The single RUNNING operation opens with its live log expanded.
    val runningOps = ops.filter { it.phase == OperationPhase.RUNNING }
    val singleRunningOpId = if (runningOps.size == 1) runningOps.first().id else null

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
                        text = "BACKGROUND OPERATIONS",
                        fontFamily = MonoFamily,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = textSecondaryColor,
                        letterSpacing = 0.4.sp
                    )
                    Text(
                        text = "Installs and removals keep running after their sheets close.",
                        fontFamily = FontFamily.Default,
                        fontSize = 12.sp,
                        color = textSecondaryColor,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                if (finishedOps.isNotEmpty()) {
                    TextButton(
                        onClick = { OperationEngine.clearFinished() },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(
                            text = "CLEAR FINISHED",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = MonoFamily,
                            letterSpacing = 0.3.sp,
                            color = accentColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (ops.isEmpty()) {
                Text(
                    text = "No background operations yet.",
                    fontFamily = MonoFamily,
                    fontSize = 12.sp,
                    color = textSecondaryColor,
                    modifier = Modifier.padding(bottom = 16.dp)
                )
            } else {
                ops.forEachIndexed { index, op ->
                    if (index > 0) {
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                    // key(): rows are newest-first, so an enqueue at the head
                    // must not reset the shifted rows' expanded-log state.
                    key(op.id) {
                        OperationRow(
                            op = op,
                            containerName = containerNames[op.request.containerId]
                                ?: shortContainerLabel(op.request.containerId),
                            autoExpandLog = op.id == singleRunningOpId,
                            textPrimaryColor = textPrimaryColor,
                            textSecondaryColor = textSecondaryColor,
                            strokeColor = strokeColor,
                            rowBgColor = rowBgColor,
                            logBgColor = logBgColor,
                            accentColor = accentColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

/** One tracked operation: header, progress / result, expandable log, actions. */
@Composable
private fun OperationRow(
    op: TrackedOperation,
    containerName: String,
    autoExpandLog: Boolean,
    textPrimaryColor: Color,
    textSecondaryColor: Color,
    strokeColor: Color,
    rowBgColor: Color,
    logBgColor: Color,
    accentColor: Color
) {
    val context = LocalContext.current
    var expanded by remember(op.id) { mutableStateOf(false) }

    // Auto-expand only fires on transitions, so a manual collapse sticks.
    LaunchedEffect(autoExpandLog) {
        if (autoExpandLog) expanded = true
    }

    // Live log tail: polled while the operation is active (its log keeps
    // growing), read once for finished operations.
    var logLines by remember(op.id) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(op.id, op.active) {
        while (op.active) {
            logLines = OperationEngine.logLines(op.id).takeLast(SHEET_LOG_LINES)
            delay(LOG_REFRESH_MS)
        }
        logLines = OperationEngine.logLines(op.id).takeLast(SHEET_LOG_LINES)
    }

    val badgeColor = phaseColor(op.phase, accentColor, textSecondaryColor)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(rowBgColor)
            .border(1.dp, strokeColor, RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = operationKindIcon(op.request.kind),
                contentDescription = null,
                tint = badgeColor,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = op.request.title,
                    fontFamily = DisplayFamily,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.1.sp,
                    color = textPrimaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (op.attempt > 1) {
                            "$containerName · ATTEMPT ${op.attempt}"
                        } else {
                            containerName
                        },
                        fontFamily = MonoFamily,
                        fontSize = 11.sp,
                        color = textSecondaryColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = phaseBadgeText(op),
                        fontFamily = MonoFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.3.sp,
                        color = badgeColor
                    )
                }
            }
        }

        if (op.active) {
            Spacer(modifier = Modifier.height(8.dp))
            if (op.progress >= 0f) {
                LinearProgressIndicator(
                    progress = { op.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = accentColor,
                    trackColor = strokeColor
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = accentColor,
                    trackColor = strokeColor
                )
            }
            if (op.detail.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = op.detail,
                    fontFamily = MonoFamily,
                    fontSize = 11.sp,
                    color = textSecondaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else if (op.message.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = op.message,
                fontFamily = FontFamily.Default,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = when (op.phase) {
                    OperationPhase.COMPLETED -> SuccessGreen
                    OperationPhase.FAILED -> ErrorRed
                    else -> textSecondaryColor
                }
            )
        }

        if (logLines.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Icon(
                    imageVector = if (expanded) {
                        Icons.Filled.KeyboardArrowUp
                    } else {
                        Icons.Filled.KeyboardArrowDown
                    },
                    contentDescription = if (expanded) {
                        "Collapse log"
                    } else {
                        "Expand log"
                    },
                    tint = textSecondaryColor,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "LOG",
                    fontFamily = MonoFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.3.sp,
                    color = textSecondaryColor
                )
            }
            if (expanded) {
                Spacer(modifier = Modifier.height(6.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(logBgColor)
                        .border(1.dp, strokeColor, RoundedCornerShape(10.dp))
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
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
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (op.active) {
                OutlinedButton(
                    onClick = { OperationEngine.cancel(op.id) },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Text(
                        text = "Cancel",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Default
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
            }
            if (op.resumable) {
                Button(
                    onClick = {
                        OperationEngine.retry(op.id)
                        OperationServiceController.ensureStarted(context)
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accentColor,
                        contentColor = TextOnAccent
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Text(
                        text = "Retry",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Default
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
            }
            if (op.finished) {
                TextButton(
                    onClick = { OperationEngine.dismiss(op.id) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Text(
                        text = "Dismiss",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Default,
                        color = textSecondaryColor
                    )
                }
            }
        }
    }
}
