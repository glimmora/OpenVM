package com.openvm

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.preference.PreferenceManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.openvm.ui.components.AppConfirmRequest
import com.openvm.ui.components.ContainerCardStats
import com.openvm.ui.onboarding.DistroPackageTips
import com.openvm.ui.screens.ChecklistItemState

/**
 * Sub-section of the Home tab (I-04 bottom bar keeps [Screen] intact and
 * splits the old single Home into Overview + Environments).
 */
enum class HomeSection {
    /** Status hero card + quick actions (default landing). */
    OVERVIEW,

    /** The full container-card grid (old Home content). */
    ENVIRONMENTS
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        /** Cross-thread cancel flag for the running clone worker. */
        private val cloneCancelFlag = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    /** Main-thread poster for clone progress ticks; lazy so plain unit tests can construct this VM. */
    private val mainThreadHandler by lazy { Handler(Looper.getMainLooper()) }

    // ── Observable Views for Jetpack Compose Bridge ────────────────────────
    var currentScreen by mutableStateOf(Screen.HOME)
    var containerConfigs by mutableStateOf<List<ContainerConfig>>(emptyList())
    var activeContainerIdState by mutableStateOf<String?>(null)
    var installingContainerIdState by mutableStateOf<String?>(null)
    var installProgressMessageState by mutableStateOf("")
    var installProgressPercentState by mutableStateOf(0)
    var containerStatsState by mutableStateOf<Map<String, ContainerCardStats>>(emptyMap())

    /** True while a GUI (X11/Wayland) session is live for [activeContainerIdState]. */
    var isGuiSessionActive by mutableStateOf(false)

    /** True while a terminal/shell session is live for [activeContainerIdState]. */
    var isShellSessionActive by mutableStateOf(false)

    var setupWelcomeVisible by mutableStateOf(false)
    var setupStepDescText by mutableStateOf("")
    var setupStepDescVisible by mutableStateOf(false)
    var setupProgress by mutableStateOf(0f)
    var setupProgressIndeterminate by mutableStateOf(true)
    var setupProgressVisible by mutableStateOf(false)
    var setupProgressStatusText by mutableStateOf("")
    var setupProgressStatusVisible by mutableStateOf(false)
    var setupChecklistVisible by mutableStateOf(false)
    var setupChecklistItems by mutableStateOf<List<ChecklistItemState>>(emptyList())
    var setupMetricsVisible by mutableStateOf(false)
    var setupInstallPath by mutableStateOf("")
    var setupStorageStatus by mutableStateOf("")
    var setupRestoreSetupVisible by mutableStateOf(false)
    var setupLogToggleText by mutableStateOf("More Information ▼")
    var setupLogCardVisible by mutableStateOf(false)
    var setupIsLogFullscreen by mutableStateOf(false)
    var setupLogText by mutableStateOf("[READY] System offline.")

    var guiLoadingVisible by mutableStateOf(false)
    var guiLoadingStatusText by mutableStateOf("")

    /** Optional free-RAM note on the GUI loading overlay; never blocks launch. */
    var guiLoadingRamHint by mutableStateOf<String?>(null)
    var guiKeyBarVisible by mutableStateOf(false)
    var guiKeyBarBottomPaddingDp by mutableStateOf(0)
    var guiHomeButtonVisible by mutableStateOf(false)

    var terminalActiveTabIndex by mutableStateOf(0)
    var terminalSessionsState by mutableStateOf<List<String>>(emptyList())

    /** Incremented whenever a session publishes a new [TerminalSession.renderedState] frame. */
    var terminalRenderGeneration by mutableStateOf(0)

    var backupRestoreRunningState by mutableStateOf(false)
    var backupRestoreProgressState by mutableStateOf(0f)
    var backupRestoreMessageState by mutableStateOf("")

    /** Which Home sub-section is visible when [currentScreen] is HOME. */
    var homeSection by mutableStateOf(HomeSection.OVERVIEW)

    var showNewContainerWizardState by mutableStateOf(false)

    /** Add environment → Create new | Import (.ovbk) chooser dialog. */
    var showAddEnvironmentChooser by mutableStateOf(false)
    var showGlobalSettingsState by mutableStateOf(false)
    var globalSettingsSectionState by mutableStateOf<String?>(null)
    var showContainerSettingsForId by mutableStateOf<String?>(null)

    /** Account management sheet (I-02 contract) for this container id. */
    var showAccountSheetForId by mutableStateOf<String?>(null)

    /** Diagnostics overlay (I-07 contract) for this container id. */
    var showDiagnosticsForId by mutableStateOf<String?>(null)

    /** Software manager sheet (card kebab) for this container id; null = hidden. */
    var showSoftwareManagerForId by mutableStateOf<String?>(null)

    /** Mode the software manager sheet opens in (Install / Remove). */
    var softwareManagerMode by mutableStateOf(SoftwareManagerMode.INSTALL)

    /** Desktop manager sheet (card kebab > Desktop) for this container id; null = hidden. */
    var showDesktopManagerForId by mutableStateOf<String?>(null)

    /** Background operations sheet (home ops card "View all"); full history + live log. */
    var showBackgroundOps by mutableStateOf(false)

    /** When set, leaving the logs screen re-opens this container's settings sheet. */
    var logsReturnToContainerId by mutableStateOf<String?>(null)

    /**
     * Bumps when the home feedback strip eligibility changes (first session stop,
     * dismiss, or feedback submitted) so [MainScreen] re-reads prefs.
     */
    var homeFeedbackStripEpoch by mutableStateOf(0)

    /**
     * First-launch onboarding carousel ("Linux on your phone").
     * Initialized from prefs in [init] so the first Compose frame never flashes Home.
     */
    var showOnboardingState by mutableStateOf(false)

    /** Interactive Learn more explorer (Settings). */
    var showLearnMoreState by mutableStateOf(false)

    /** Full-page Experimental settings (Wayland, tawcroot). */
    var showExperimentalSettingsState by mutableStateOf(false)

    /** Full-page Big screen (scrcpy) companion settings. */
    var showBigScreenSettingsState by mutableStateOf(false)

    /** Full-page Post-Quantum Security status (NIST crypto self-test + keyring). */
    var showPqSecurityState by mutableStateOf(false)

    /**
     * When non-null, show package tips for this distro id (e.g. "debian").
     * Use [showDistroTipsChooserState] when the user should pick a distro first.
     */
    var showDistroTipsForDistro by mutableStateOf<String?>(null)
    var showDistroTipsChooserState by mutableStateOf(false)

    /** Optional container id to open Terminal from the tips sheet. */
    var distroTipsTerminalContainerId by mutableStateOf<String?>(null)

    var isPillHidden by mutableStateOf(true)
    var menuExpanded by mutableStateOf(false)
    var isDraggingPill by mutableStateOf(false)
    var currentDrawX by mutableStateOf(0f)
    var currentDrawY by mutableStateOf(0f)
    var isImeVisible by mutableStateOf(false)
    var isCtrlActive by mutableStateOf(false)
    var isAltActive by mutableStateOf(false)
    var isShiftActive by mutableStateOf(false)
    var isFnActive by mutableStateOf(false)
    var isGuiCtrlActive by mutableStateOf(false)
    var isGuiAltActive by mutableStateOf(false)
    var isGuiShiftActive by mutableStateOf(false)
    var isGuiFnActive by mutableStateOf(false)

    /** Bumped to trigger a short shake animation + haptic on the edge pill (low-RAM alerts). */
    var sessionShakeNonce by mutableStateOf(0)

    // ── Low free-RAM pill while GUI is active (≤500 MB warn / ≤250 MB critical) ─
    var lowRamPhase by mutableStateOf(LowRamPillPhase.None)
    var lowRamAvailMb by mutableStateOf(0)

    /** User dismissed the ≤500 MB chip (ignored once critical). */
    var lowRamWarningDismissed by mutableStateOf(false)

    /** Last low-RAM phase that already played its entrance shake. */
    var lowRamLastShakePhase by mutableStateOf(LowRamPillPhase.None)

    /**
     * After a successful install, Home shows [com.openvm.ui.components.InstallCompleteDialog]
     * for this container id (next-action celebration).
     */
    var installCompleteContainerId by mutableStateOf<String?>(null)

    /**
     * Atomically claim the install-complete dialog for one next action
     * (desktop / terminal / tips / dismiss).
     *
     * @return the container id, or null if the dialog was already claimed.
     */
    fun consumeInstallCompleteContainerId(): String? {
        val id = installCompleteContainerId ?: return null
        installCompleteContainerId = null
        return id
    }

    /** Generic Compose confirm (delete / abort / stop session). */
    var appConfirmRequest by mutableStateOf<AppConfirmRequest?>(null)

    // ── Clone environment (duplicating an installed container) ──────────────

    /** True while a rootfs copy for a clone is running on a worker thread. */
    var cloneProgressActive by mutableStateOf(false)

    /** Display name of the container being cloned (shown in the dialog). */
    var cloneProgressName by mutableStateOf("")

    /** Copy progress 0..100 by entry count. */
    var cloneProgressPercent by mutableStateOf(0)

    /** When non-null, MainScreen shows a clone failure dialog with this text. */
    var cloneProgressError by mutableStateOf<String?>(null)

    /**
     * Starts tracking a clone. Call on the main thread before the worker
     * starts; resets any previous cancel request.
     */
    fun beginClone(displayName: String) {
        cloneCancelFlag.set(false)
        cloneProgressName = displayName
        cloneProgressPercent = 0
        cloneProgressError = null
        cloneProgressActive = true
    }

    /**
     * Progress tick from the clone worker. Safe to call from any thread;
     * the state write is posted to the main thread.
     */
    fun updateCloneProgress(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        mainThreadHandler.post {
            if (cloneProgressActive) {
                cloneProgressPercent = clamped
            }
        }
    }

    /**
     * Ends clone tracking; a non-null [errorMessage] surfaces the failure
     * dialog. Call (or post) on the main thread.
     */
    fun endClone(errorMessage: String?) {
        cloneProgressActive = false
        cloneProgressPercent = 0
        cloneProgressError = errorMessage
    }

    /** User tapped Cancel in the clone progress dialog. */
    fun requestCloneCancel() {
        cloneCancelFlag.set(true)
    }

    /** True once cancel was requested for the running clone. */
    fun isCloneCancelRequested(): Boolean = cloneCancelFlag.get()

    /** Install failure message shown as Compose confirm (OK only). */
    var installFailedMessage by mutableStateOf<String?>(null)

    /** Install failure stage label (e.g. "Download") shown with [installFailedMessage]. */
    var installFailedStage by mutableStateOf<String?>(null)

    /** Container id whose install failed last (drives Retry / Delete actions). */
    var installFailedContainerId by mutableStateOf<String?>(null)

    /**
     * When true, [MainScreen] peeks [CrashReportCoordinator] and shows Compose crash UI.
     * Set by [CrashReportCoordinator.maybeShowPrompt] instead of AppCompat dialogs.
     */
    var showCrashReportPrompt by mutableStateOf(false)

    /** First GUI session coach mark (Compose overlay on GuiScreen). */
    var showGuiFirstRunCoach by mutableStateOf(false)

    fun requestExperimentalSettings() {
        if (!FeatureGates.experimentalSettingsVisible()) return
        showExperimentalSettingsState = true
    }

    fun requestConfirm(request: AppConfirmRequest) {
        appConfirmRequest = request
    }

    fun clearConfirm() {
        appConfirmRequest = null
    }

    init {
        // Read onboarding flag before first frame — never start false then flip true.
        showOnboardingState = try {
            val prefs = PreferenceManager.getDefaultSharedPreferences(application)
            !prefs.getBoolean(DistroPackageTips.PREF_ONBOARDING_COMPLETED, false)
        } catch (_: Exception) {
            false
        }
    }
}
