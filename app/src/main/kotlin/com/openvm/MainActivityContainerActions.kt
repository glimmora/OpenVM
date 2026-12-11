package com.openvm

import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Container install/settings */

internal fun MainActivity.handleOnInstall(container: ContainerConfig) {
    setActiveContainerId(container.id)
    lastPhaseMessage = "" // Clear previous phase info for new install
    // Apply user selections from the container config to bootstrap
    bootstrap.applyContainerPreset(container)
    welcomeContainer.visibility = View.GONE
    // Show installing progress on the card
    containerAdapter.setInstallingContainer(container.id)
    startFullBootstrap()
}

internal fun MainActivity.handleOnSettings(container: ContainerConfig) {
    showContainerSettingsForId = container.id
}
