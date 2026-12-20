package com.openvm.ui.screens

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.openvm.ContainerConfig
import com.openvm.ContainerManager
import com.openvm.MainActivity
import com.openvm.MainViewModel
import com.openvm.handleOnInstall
import com.openvm.ui.components.ContainerCardActionHandlers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * I-04 card-action wiring, kept out of MainScreen.kt (line-limit rule).
 * Hosts the overflow-menu handlers (Clone / Account / Diagnostics /
 * Retry / Delete) plus the clone-in-progress state they share.
 */
internal class CardActionHost(
    val handlers: ContainerCardActionHandlers,
    /** Environment name while a clone runs; null when idle. */
    val cloneName: MutableState<String?>
)

/**
 * Builds the [ContainerCardActionHandlers] provided to container cards via
 * [com.openvm.ui.components.LocalContainerCardActions]:
 * - Clone → ContainerManager.cloneContainer (I-06 contract) on IO, with a
 *   progress dialog + result dialog.
 * - Account → I-02 AccountManagementSheet via [MainViewModel.showAccountSheetForId].
 * - Diagnostics → I-07 DiagnosticsScreen via [MainViewModel.showDiagnosticsForId].
 * - Retry install → re-applies the preset and restarts the setup service
 *   (SetupForegroundService.start) through the existing MainActivity flow.
 * - Delete → standard confirm dialog via [MainScreenActions.onDelete].
 */
@Composable
internal fun rememberCardActionHost(
    context: Context,
    viewModel: MainViewModel,
    actions: MainScreenActions
): CardActionHost {
    val scope = rememberCoroutineScope()
    val cloneName = remember { mutableStateOf<String?>(null) }
    // Clone results (success or failure) shown as a dialog (UI policy: no toasts).
    var cloneResultMessage by remember { mutableStateOf<String?>(null) }
    val mainActivity = remember(context) { context as? MainActivity }

    val retryInstall: (ContainerConfig) -> Unit = remember(mainActivity, actions, viewModel) {
        { container ->
            // Fresh failure state must clear before the retry kicks off.
            viewModel.installFailedMessage = null
            viewModel.installFailedStage = null
            viewModel.installFailedContainerId = null
            mainActivity?.handleOnInstall(container)
                ?: actions.onInstall(container)
        }
    }

    val deleteContainer: (ContainerConfig) -> Unit = remember(mainActivity, actions, viewModel) {
        { container ->
            viewModel.installFailedMessage = null
            viewModel.installFailedStage = null
            viewModel.installFailedContainerId = null
            actions.onDelete(container)
        }
    }

    val handlers = remember(context, mainActivity, actions, viewModel, scope, cloneName) {
        ContainerCardActionHandlers(
            onClone = { container ->
                cloneName.value = container.name
                val manager = ContainerManager(context)
                scope.launch {
                    // I-06 contract: cloneContainer(id): Result<String>
                    val result = withContext(Dispatchers.IO) {
                        try {
                            manager.cloneContainer(container.id)
                        } catch (t: Throwable) {
                            Result.failure(t)
                        }
                    }
                    cloneName.value = null
                    result.fold(
                        onSuccess = { _ ->
                            mainActivity?.refreshContainers()
                            cloneResultMessage = "Cloned “${container.name}”"
                        },
                        onFailure = { t ->
                            cloneResultMessage = "Clone failed: ${t.message ?: "unknown error"}"
                        }
                    )
                }
            },
            onAccount = { container ->
                viewModel.showAccountSheetForId = container.id
            },
            onDiagnostics = { container ->
                viewModel.showDiagnosticsForId = container.id
            },
            onRetryInstall = retryInstall,
            onDelete = deleteContainer
        )
    }

    cloneResultMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { cloneResultMessage = null },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { cloneResultMessage = null }) {
                    Text("OK")
                }
            }
        )
    }

    return CardActionHost(handlers = handlers, cloneName = cloneName)
}
