package com.openvm

import android.os.Build
import android.util.Log
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Bootstrap */

internal fun MainActivity.startFullBootstrap() {
    isTaskInProgress = true
    btnPrimaryAction.visibility = View.GONE
    welcomeContainer.visibility = View.GONE

    // Hide legacy setupView elements since we are showing the Home screen
    progressBar.visibility = View.GONE
    tvProgressStatus.visibility = View.GONE
    tvStepDescription.visibility = View.GONE
    checklistContainer.visibility = View.GONE
    pendingStep = null
    pendingChoices = null
    pendingInputHint = null

    metricsCard.visibility = View.GONE
    btnRestoreSetup.visibility = View.GONE
    btnToggleLogs.visibility = View.VISIBLE
    logCardView.visibility = View.GONE // Hidden by default, toggled by btnToggleLogs

    logToMini("Starting Advanced UI Setup Wizard (background-capable)...")

    // Delegate the entire install to the foreground service so it can
    // continue even when the user navigates away / closes the app.
    // Pass the active container's config so the service applies the preset.
    //
    // The service MUST be started BEFORE the POST_NOTIFICATIONS request below:
    // requestPermissions puts the system dialog on top and the activity loses
    // focus — on Android 14+ (observed on Android 17) a startForegroundService
    // fired from that paused state is rejected by the system, the service is
    // never created, and the install silently never starts (the container
    // card stays "Not installed" forever). Starting the FGS while the app is
    // fully foreground is always permitted; the notification permission only
    // controls drawer visibility, not the FGS itself.
    val configJson = activeContainerId?.let { id ->
        containerManager.getContainer(id)?.toJson()?.toString()
    }
    SetupForegroundService.start(this, configJson)
    switchToHomeTab()

    // Request POST_NOTIFICATIONS permission on Android 13+ — after the FGS
    // start, so a paused activity can never block the install kick-off.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 9001)
        }
    }
}

internal fun MainActivity.onSetupComplete(completedContainerId: String? = null) {
    Log.d("OpenVMDebug", "onSetupComplete() called. isTaskInProgress=$isTaskInProgress id=$completedContainerId", Throwable())
    runOnUiThread {
        try {
            isSetupComplete = true
            isTaskInProgress = false
            updateChecklist("installation complete")

            // Visibility updates
            tvStepDescription.visibility = View.GONE
            tvProgressStatus.visibility = View.GONE
            btnPrimaryAction.visibility = View.GONE
            progressBar.visibility = View.GONE
            checklistContainer.visibility = View.GONE
            btnToggleLogs.visibility = View.VISIBLE
            logCardView.visibility = View.GONE
            metricsCard.visibility = View.VISIBLE
            footerAction.visibility = View.GONE
            tabLayout.visibility = View.VISIBLE

            // Resolve which container finished install/restore (prefer explicit id).
            // Do NOT fall back to getContainers().firstOrNull() — that launched the
            // first card when the newly installed/restored id was missing.
            val installingHint = installingContainerIdState
                ?: (if (isLateInit_containerAdapter()) containerAdapter.getInstallingContainerId() else null)
            val cid = InstallCompleteTarget.resolve(
                completedContainerId = completedContainerId,
                installingHint = installingHint,
                activeInstallingId = SetupForegroundService.activeInstallingContainerId,
                lastCompleteInstallId = SetupForegroundService.lastCompleteContainerId,
                lastCompleteRestoreId = BackupRestoreService.lastCompleteContainerId,
                activeContainerId = activeContainerId,
            )

            if (cid != null) {
                containerManager.markInstalled(cid)
                // Always bind selection to the container that just finished so
                // Install Complete → Launch Desktop/Terminal hits the right rootfs.
                setActiveContainerId(cid)
            }
            // Disk fallback: root/launch.sh present ⇒ READY even if id resolution failed.
            containerManager.reconcileInstalledFlags()

            // Refresh container adapter list so card displays action buttons (Launch GUI, Terminal)
            containerAdapter.updateContainers(containerManager.getContainers())
            containerAdapter.setInstallingContainer(null)

            // Seed storage bar immediately + ensure poller is running (home tab used to stop it).
            if (cid != null) {
                seedContainerStorageStats(cid)
            }
            startStatsPoller()
            statsPoller.requestImmediateStorageRefresh(cid)

            // Transition to Home tab
            if (tabLayout.tabCount > 0) {
                val tab = tabLayout.getTabAt(0)
                if (tabLayout.selectedTabPosition != 0) {
                    tab?.select()
                } else {
                    switchToHomeTab()
                }
            } else {
                switchToHomeTab()
            }

            // Celebration + next actions (tips offered from the complete dialog).
            if (cid != null) {
                viewModel.installCompleteContainerId = cid
            }
        } catch (e: Throwable) {
            Log.e("MainActivity", "onSetupComplete error", e)
        }
    }
}

internal fun MainActivity.abortInstallation() {
    runOnUiThread {
        try {
            // Stop foreground service
            SetupForegroundService.stop(this)
            isTaskInProgress = false

            // Hide progress UI elements
            tvStepDescription.visibility = View.GONE
            tvProgressStatus.visibility = View.GONE
            progressBar.visibility = View.GONE
            checklistContainer.visibility = View.GONE
            btnToggleLogs.visibility = View.GONE
            logCardView.visibility = View.GONE

            // Clear adapter installing container
            containerAdapter.setInstallingContainer(null)

            // Delete and clean up the active container
            val cid = activeContainerId
            if (cid != null) {
                containerManager.removeContainer(cid)
                setActiveContainerId(null)
            }

            // Refresh containers list
            containerAdapter.updateContainers(containerManager.getContainers())
            btnAddContainer.visibility = if (containerManager.canAddMore()) View.VISIBLE else View.GONE

            switchToHomeTab()
        } catch (e: Exception) {
            Log.e("MainActivity", "abortInstallation error", e)
        }
    }
}

/**
 * DEBUG: start DE conversion as a foreground job (survives Home / settings dismiss).
 * Marks the container as "installing" so progress + View Logs use the setup log buffer.
 */
internal fun MainActivity.handleStartDesktopDeConvert(containerId: String, targetDe: String) {
    androidx.appcompat.app.AlertDialog.Builder(this)
        .setTitle("Desktop conversion unavailable")
        .setMessage("DE conversion is not supported in open-source builds.")
        .setPositiveButton(android.R.string.ok, null)
        .show()
}
