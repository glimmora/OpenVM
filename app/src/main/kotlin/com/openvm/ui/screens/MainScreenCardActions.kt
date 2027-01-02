package com.openvm.ui.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.openvm.ContainerConfig
import com.openvm.ContainerManager
import com.openvm.MainActivity
import com.openvm.MainViewModel
import com.openvm.SoftwareManagerMode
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
 * - Clone → ContainerManager.cloneContainer (I-06 contract) on IO, with the
 *   shared clone progress / failure dialogs in MainScreen.
 * - Account → I-02 AccountManagementSheet via [MainViewModel.showAccountSheetForId].
 * - Diagnostics → I-07 DiagnosticsScreen via [MainViewModel.showDiagnosticsForId].
 * - Retry install → re-applies the preset and restarts the setup service
 *   (SetupForegroundService.start) through the existing MainActivity flow.
 * - Delete → standard confirm dialog via [MainScreenActions.onDelete].
 * - Install / Remove software → opens the SoftwareManagerSheet for this
 *   container in the matching [com.openvm.SoftwareManagerMode] via
 *   [MainViewModel.showSoftwareManagerForId].
 */
@Composable
internal fun rememberCardActionHost(
    context: Context,
    viewModel: MainViewModel,
    actions: MainScreenActions
): CardActionHost {
    val scope = rememberCoroutineScope()
    val cloneName = remember { mutableStateOf<String?>(null) }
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
                viewModel.beginClone(container.name)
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
                    result.fold(
                        onSuccess = { _ ->
                            viewModel.endClone(null)
                            mainActivity?.refreshContainers()
                        },
                        onFailure = { t ->
                            viewModel.endClone(
                                t.message ?: "Could not clone this environment."
                            )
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
            onDelete = deleteContainer,
            onInstallSoftware = { container ->
                viewModel.softwareManagerMode = SoftwareManagerMode.INSTALL
                viewModel.showSoftwareManagerForId = container.id
            },
            onRemoveSoftware = { container ->
                viewModel.softwareManagerMode = SoftwareManagerMode.REMOVE
                viewModel.showSoftwareManagerForId = container.id
            },
            onDesktop = { container ->
                viewModel.showDesktopManagerForId = container.id
            },
            // Kebab → Export to file (.ovbk): per-environment action.
            onExport = { container -> actions.onExportClick(container) }
        )
    }

    return CardActionHost(handlers = handlers, cloneName = cloneName)
}
