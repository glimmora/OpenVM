package com.openvm.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.ContainerConfig
import com.openvm.CrashReportCoordinator
import com.openvm.MainViewModel
import com.openvm.ui.components.AppConfirmDialog
import com.openvm.ui.components.CrashRecoveryDialog
import com.openvm.ui.components.InstallCompleteDialog
import com.openvm.ui.theme.ErrorRed
import com.openvm.ui.onboarding.DistroPackageTips

/**
 * Overlay dialogs owned by [MainScreen] — kept out of MainScreen.kt for the line-limit rule.
 */
@Composable
fun MainScreenOverlayDialogs(
    context: Context,
    viewModel: MainViewModel,
    containerConfigs: List<ContainerConfig>,
    isDarkTheme: Boolean,
    onLaunchGui: (ContainerConfig) -> Unit,
    onLaunchShell: (ContainerConfig) -> Unit,
    onViewLogs: (returnToContainerId: String?) -> Unit,
    /** I-04: restart the install service for a failed container. */
    onRetryInstall: (ContainerConfig) -> Unit = {},
    /** I-04: delete the failed container (goes through confirm flow). */
    onDeleteContainer: (ContainerConfig) -> Unit = {},
) {
    val confirm = viewModel.appConfirmRequest
    if (confirm != null) {
        AppConfirmDialog(request = confirm, isDarkTheme = isDarkTheme)
    }

    // State-driven notices (dialogs only — no transient popups).
    var retryTargetMissing by remember { mutableStateOf(false) }
    var crashReportSaved by remember { mutableStateOf(false) }

    val installFail = viewModel.installFailedMessage
    if (installFail != null) {
        // Resolve which container failed (contract: installFailed flag from the
        // install pipeline; fall back to the only pending container).
        val failedContainer = containerConfigs.firstOrNull { it.installFailed }
            ?: containerConfigs.firstOrNull { !it.isInstalled }
        val stageLabel = resolveInstallStage(installFail).label
        InstallFailedDialog(
            message = installFail,
            stageLabel = stageLabel,
            containerName = failedContainer?.name,
            onRetry = {
                viewModel.installFailedMessage = null
                viewModel.installFailedStage = null
                viewModel.installFailedContainerId = null
                val target = failedContainer
                if (target != null) {
                    onRetryInstall(target)
                } else {
                    retryTargetMissing = true
                }
            },
            onViewLogs = {
                viewModel.installFailedMessage = null
                viewModel.installFailedStage = null
                viewModel.installFailedContainerId = null
                onViewLogs(null)
            },
            onDelete = {
                viewModel.installFailedMessage = null
                viewModel.installFailedStage = null
                viewModel.installFailedContainerId = null
                val target = failedContainer
                if (target != null) {
                    onDeleteContainer(target)
                }
            },
            onDismiss = {
                viewModel.installFailedMessage = null
                viewModel.installFailedStage = null
                viewModel.installFailedContainerId = null
            }
        )
    }

    val completeId = viewModel.installCompleteContainerId
    if (completeId != null) {
        // Resolve by id at composition and again at click time so we never launch a
        // stale/wrong card if the list refreshed after the dialog opened.
        val finished = containerConfigs.find { it.id == completeId }
            ?: viewModel.containerConfigs.find { it.id == completeId }
        val name = finished?.name ?: "Environment"
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val tipsCallback: (() -> Unit)? = if (finished != null &&
            !prefs.getBoolean(DistroPackageTips.tipsSeenKey(finished.distro), false)
        ) {
            {
                // One-shot: Tips must not race with Launch desktop (double-tap /
                // card under dialog / pending low-RAM continue).
                val id = viewModel.consumeInstallCompleteContainerId()
                if (id != null) {
                    val tipTarget = viewModel.containerConfigs.find { it.id == id } ?: finished
                    viewModel.distroTipsTerminalContainerId = tipTarget.id
                    viewModel.showDistroTipsForDistro = tipTarget.distro
                }
            }
        } else {
            null
        }
        InstallCompleteDialog(
            environmentName = name,
            onLaunchDesktop = {
                val id = viewModel.consumeInstallCompleteContainerId() ?: return@InstallCompleteDialog
                val target = viewModel.containerConfigs.find { it.id == id }
                    ?: finished?.takeIf { it.id == id }
                if (target != null) onLaunchGui(target)
            },
            onOpenTerminal = {
                val id = viewModel.consumeInstallCompleteContainerId() ?: return@InstallCompleteDialog
                val target = viewModel.containerConfigs.find { it.id == id }
                    ?: finished?.takeIf { it.id == id }
                if (target != null) onLaunchShell(target)
            },
            onShowTips = tipsCallback,
            onDismiss = { viewModel.consumeInstallCompleteContainerId() },
        )
    }

    if (viewModel.showCrashReportPrompt) {
        val pending = CrashReportCoordinator.peekPending(context)
        if (pending == null) {
            viewModel.showCrashReportPrompt = false
        } else {
            CrashReportCoordinator.markPromptVisible(true)
            CrashRecoveryDialog(
                pending = pending,
                onSendReport = { note ->
                    CrashReportCoordinator.submit(context, pending, note)
                    CrashReportCoordinator.markPromptVisible(false)
                    viewModel.showCrashReportPrompt = false
                    crashReportSaved = true
                },
                onDismiss = {
                    CrashReportCoordinator.clearPending(context)
                    CrashReportCoordinator.markPromptVisible(false)
                    viewModel.showCrashReportPrompt = false
                },
                onNeverAsk = {
                    CrashReportCoordinator.setNeverPrompt(context, true)
                    CrashReportCoordinator.clearPending(context)
                    CrashReportCoordinator.markPromptVisible(false)
                    viewModel.showCrashReportPrompt = false
                },
                onViewLogs = {
                    CrashReportCoordinator.clearPending(context)
                    CrashReportCoordinator.markPromptVisible(false)
                    viewModel.showCrashReportPrompt = false
                    onViewLogs(null)
                },
            )
        }
    }

    if (retryTargetMissing) {
        AlertDialog(
            onDismissRequest = { retryTargetMissing = false },
            title = { Text("Environment not found") },
            text = {
                Text("Could not find the failed environment — it may have been removed.")
            },
            confirmButton = {
                TextButton(onClick = { retryTargetMissing = false }) {
                    Text("OK")
                }
            }
        )
    }
    if (crashReportSaved) {
        AlertDialog(
            onDismissRequest = { crashReportSaved = false },
            title = { Text("Crash report saved") },
            text = {
                Text("Thanks — the crash report was saved on this device. Nothing was uploaded.")
            },
            confirmButton = {
                TextButton(onClick = { crashReportSaved = false }) {
                    Text("OK")
                }
            }
        )
    }
}

/**
 * Install failure dialog (I-04): shows the failing stage + error text and
 * offers Retry (restarts the install service), View logs, and Delete
 * container. Replaces the old OK-only variant.
 */
@Composable
private fun InstallFailedDialog(
    message: String,
    stageLabel: String,
    containerName: String?,
    onRetry: () -> Unit,
    onViewLogs: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        // Dialog chassis rides the large step of the rounded shape ramp.
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = "Installation failed",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Default
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "Stage: $stageLabel",
                    color = ErrorRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Default
                )
                if (containerName != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Environment: $containerName",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Default
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Default,
                    lineHeight = 18.sp
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(
                    text = "Retry install",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Default
                )
            }
        },
        dismissButton = {
            Column {
                OutlinedButton(
                    onClick = onViewLogs,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "View logs",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Default
                    )
                }
                if (containerName != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = onDelete,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = androidx.compose.ui.graphics.Color.Transparent,
                            contentColor = ErrorRed
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Delete container",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Default
                        )
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Not now",
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Default,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    )
}
