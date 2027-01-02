package com.openvm.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import com.openvm.ContainerConfig

/**
 * Wire-up for container-card actions that live OUTSIDE the card's own
 * callback list (I-04). [ContainerCardsGrid] (not owned by this task)
 * does not forward new callbacks, so the card reads these handlers from
 * a CompositionLocal provided by [com.openvm.ui.screens.MainScreen].
 *
 * A null value disables the overflow menu entirely — no dead buttons.
 */
data class ContainerCardActionHandlers(
    /** Clone via ContainerManager.cloneContainer (I-06 contract). */
    val onClone: (ContainerConfig) -> Unit,
    /** Open the I-02 AccountManagementSheet for this container. */
    val onAccount: (ContainerConfig) -> Unit,
    /** Open the I-07 DiagnosticsScreen overlay for this container. */
    val onDiagnostics: (ContainerConfig) -> Unit,
    /** Retry a failed install for this container. */
    val onRetryInstall: (ContainerConfig) -> Unit,
    /** Delete this container (goes through the standard confirm flow). */
    val onDelete: (ContainerConfig) -> Unit,
    /** Open the Install-software sheet for this container. */
    val onInstallSoftware: (ContainerConfig) -> Unit,
    /** Open the Remove-software sheet for this container. */
    val onRemoveSoftware: (ContainerConfig) -> Unit,
    /** Open the Desktop manager sheet (change / install / remove) for this container. */
    val onDesktop: (ContainerConfig) -> Unit,
    /** Export this environment to a .ovbk file (password prompt + SAF picker). */
    val onExport: (ContainerConfig) -> Unit
)

val LocalContainerCardActions = staticCompositionLocalOf<ContainerCardActionHandlers?> {
    null
}
