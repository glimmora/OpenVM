package com.openvm.ui.screens

import androidx.compose.runtime.Composable
import com.openvm.MainViewModel
import com.openvm.SoftwareManagerMode
import com.openvm.ui.sheets.SoftwareManagerSheet

/**
 * Hosts the Install / Remove software sheet opened from the environment-card
 * kebab ([com.openvm.ui.components.LocalContainerCardActions] handlers).
 * Kept out of MainScreen.kt for the line-limit rule — the sheet is fully
 * driven by [MainViewModel.showSoftwareManagerForId] / [softwareManagerMode].
 */
@Composable
internal fun MainScreenSoftwareManagerSheet(
    viewModel: MainViewModel,
    isDarkTheme: Boolean
) {
    val containerId = viewModel.showSoftwareManagerForId ?: return
    val mode: SoftwareManagerMode = viewModel.softwareManagerMode
    SoftwareManagerSheet(
        containerId = containerId,
        mode = mode,
        onDismiss = { viewModel.showSoftwareManagerForId = null },
        isDarkTheme = isDarkTheme
    )
}
