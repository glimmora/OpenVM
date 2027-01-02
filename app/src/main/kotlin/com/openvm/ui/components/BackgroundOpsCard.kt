package com.openvm.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.openvm.ContainerManager
import com.openvm.ops.OperationEngine
import com.openvm.ops.OperationKind
import com.openvm.ops.OperationPhase
import com.openvm.ops.OperationServiceController
import com.openvm.ops.TrackedOperation
import com.openvm.ui.theme.DividerLight
import com.openvm.ui.theme.DisplayFamily
import com.openvm.ui.theme.MonoFamily
import com.openvm.ui.theme.StrokeDark

/** Active-op rows rendered on the Home card before the "+N more" link. */
private const val MAX_ACTIVE_ROWS = 3

/**
 * Icon for one operation kind. Software batches ride the download glyph and
 * desktop batches the desktop glyph — the same two marks the environment
 * cards already use, so the card reads as part of the deck.
 */
internal fun operationKindIcon(kind: OperationKind): ImageVector = when (kind) {
    OperationKind.SOFTWARE_INSTALL,
    OperationKind.SOFTWARE_REMOVE -> Icons.Filled.Download

    OperationKind.DESKTOP_INSTALL,
    OperationKind.DESKTOP_REMOVE -> Icons.Filled.DesktopWindows
}

/** Short fallback label for a container id that no longer resolves. */
internal fun shortContainerLabel(id: String): String =
    if (id.length > 8) id.takeLast(8) else id

/**
 * Container display names for every environment referenced by [ops]. Looked
 * up through [ContainerManager] once per distinct id-set (progress ticks do
 * not re-read prefs) and cached; a missing environment (deleted while a
 * batch was tracked) falls back to its short id instead of crashing.
 */
@Composable
internal fun rememberContainerDisplayNames(ops: List<TrackedOperation>): Map<String, String> {
    val context = LocalContext.current
    val ids = ops.map { it.request.containerId }.distinct()
    val idsKey = ids.joinToString(separator = ",")
    return remember(idsKey) {
        val manager = ContainerManager(context)
        ids.associateWith { id ->
            try {
                manager.getContainer(id)?.name?.takeIf { it.isNotBlank() }
                    ?: shortContainerLabel(id)
            } catch (_: Exception) {
                shortContainerLabel(id)
            }
        }
    }
}

/** Android 13+ and POST_NOTIFICATIONS still missing (onboarding fallback row). */
private fun needsNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) != PackageManager.PERMISSION_GRANTED

/** Card phase readout: queued label, or a percent once the runner can estimate. */
private fun activePhaseText(op: TrackedOperation): String = when (op.phase) {
    OperationPhase.QUEUED -> "QUEUED"
    OperationPhase.RUNNING -> if (op.progress >= 0f) {
        "${(op.progress.coerceIn(0f, 1f) * 100).toInt()}%"
    } else {
        "RUNNING"
    }

    else -> op.phase.name
}

/**
 * Home card for tracked background operations ([OperationEngine]): live
 * progress rows for running batches (software / desktop install & remove),
 * a resume strip for operations that stopped without a verdict, and a
 * "View all" jump into the full operations sheet. Renders nothing while
 * there is nothing active and nothing resumable.
 */
@Composable
fun BackgroundOpsCard(
    onOpenSheet: () -> Unit,
    isDarkTheme: Boolean
) {
    val context = LocalContext.current
    val ops by OperationEngine.operations.collectAsState()

    val activeOps = ops.filter { it.active }
    val resumableOps = ops.filter { it.resumable }
    val anyActive = activeOps.isNotEmpty()

    // Every state hook stays unconditional; only the layout is skipped when
    // the card has nothing to say.
    var notificationsBlocked by remember { mutableStateOf(false) }
    LaunchedEffect(anyActive) {
        if (anyActive) {
            // Service heal: restarts the foreground service when the process
            // died and the user just reopened the app on a tracked batch.
            OperationServiceController.ensureStarted(context)
            notificationsBlocked = needsNotificationPermission(context)
        } else {
            notificationsBlocked = false
        }
    }
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsBlocked = !granted && needsNotificationPermission(context)
    }
    val containerNames = rememberContainerDisplayNames(ops)

    if (activeOps.isEmpty() && resumableOps.isEmpty()) return

    val accent = MaterialTheme.colorScheme.primary
    val borderColor = if (isDarkTheme) StrokeDark else DividerLight

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        // Header: mono label, live count, sheet jump.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "BACKGROUND OPS",
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = MonoFamily,
                letterSpacing = 0.3.sp
            )
            if (anyActive) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${activeOps.size} ACTIVE",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFamily,
                    letterSpacing = 0.3.sp
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            TextButton(
                onClick = onOpenSheet,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.height(28.dp)
            ) {
                Text(
                    text = "VIEW ALL",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFamily,
                    letterSpacing = 0.3.sp
                )
            }
        }

        // Notification fallback: without POST_NOTIFICATIONS the live-progress
        // notification cannot show while the app is backgrounded.
        if (notificationsBlocked) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Notifications are off — tap to enable live progress",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Default,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp)
                ) {
                    Text(
                        text = "ENABLE",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = MonoFamily,
                        letterSpacing = 0.3.sp
                    )
                }
            }
        }

        // Live rows for the newest operations (capped, rest behind "View all").
        activeOps.take(MAX_ACTIVE_ROWS).forEach { op ->
            Spacer(modifier = Modifier.height(10.dp))
            ActiveOpRow(
                op = op,
                containerName = containerNames[op.request.containerId]
                    ?: shortContainerLabel(op.request.containerId),
                onCancel = { OperationEngine.cancel(op.id) }
            )
        }
        if (activeOps.size > MAX_ACTIVE_ROWS) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "+${activeOps.size - MAX_ACTIVE_ROWS} MORE",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = MonoFamily,
                letterSpacing = 0.3.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenSheet)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }

        // Interrupted / failed / cancelled batches: offer a one-tap resume.
        if (resumableOps.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(borderColor)
            )
            Spacer(modifier = Modifier.height(10.dp))
            val resumableLabel = if (resumableOps.size == 1) {
                "1 interrupted operation"
            } else {
                "${resumableOps.size} interrupted operations"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = resumableLabel.uppercase(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFamily,
                    letterSpacing = 0.3.sp,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        resumableOps.forEach { OperationEngine.retry(it.id) }
                        OperationServiceController.ensureStarted(context)
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp)
                ) {
                    Text(
                        text = "RESUME ALL",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = MonoFamily,
                        letterSpacing = 0.3.sp
                    )
                }
                TextButton(
                    onClick = {
                        resumableOps.forEach { OperationEngine.dismiss(it.id) }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp)
                ) {
                    Text(
                        text = "DISMISS ALL",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = MonoFamily,
                        letterSpacing = 0.3.sp
                    )
                }
            }
        }
    }
}

/** One live operation: icon, title, container, phase, progress, cancel. */
@Composable
private fun ActiveOpRow(
    op: TrackedOperation,
    containerName: String,
    onCancel: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = operationKindIcon(op.request.kind),
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = op.request.title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = DisplayFamily,
                    letterSpacing = 0.1.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = containerName,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        fontFamily = MonoFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = activePhaseText(op),
                        color = if (op.phase == OperationPhase.RUNNING) {
                            accent
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = MonoFamily,
                        letterSpacing = 0.3.sp
                    )
                }
            }
            IconButton(
                onClick = onCancel,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Cancel ${op.request.title}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        if (op.progress >= 0f) {
            LinearProgressIndicator(
                progress = { op.progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = accent,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = accent,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }
        if (op.detail.isNotEmpty()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = op.detail,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                fontFamily = MonoFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
