package com.openvm.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.openvm.ui.utils.performClickHaptic
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.openvm.ContainerConfig
import com.openvm.ContainerImageCatalog
import com.openvm.ContainerManager
import com.openvm.GuestAccountManager
import com.openvm.pq.GuestPasswordVault
import com.openvm.InstallCardProgress
import com.openvm.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun NewContainerSheet(
    onContainerCreated: (ContainerConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val defaultPrefs = remember { androidx.preference.PreferenceManager.getDefaultSharedPreferences(context) }
    val waylandEnabled = remember { com.openvm.FeatureGates.isWaylandEnabled(context) }
    val toggleHidden = remember { defaultPrefs.getBoolean("togglehidden", false) }
    // Debug Settings → Developer Override can toggle legacy package install (debug only)
    val legacyPackageInstall = remember {
        com.openvm.FeatureGates.legacyPackageInstallAllowed() &&
            defaultPrefs.getBoolean(PREF_LEGACY_PACKAGE_INSTALL, false)
    }
    // Advanced wizard (step 2 + extra DEs/WMs) only with legacy package install
    val showAdvancedWizard = legacyPackageInstall

    var currentStep by rememberSaveable { mutableStateOf(0) }
    // Prebuilt: 4-step wizard (distro → variant → account → review);
    // legacy package install keeps its 2-step flow.
    val wizardSteps = if (showAdvancedWizard) 2 else 4
    val maxStep = wizardSteps - 1

    // RAM-based default: Alpine for ~4–6 GB phones, Debian for 6 GB+
    val totalRamMb = remember(context) { deviceTotalRamMb(context) }
    val recommendedDistro = remember(totalRamMb) {
        recommendedDistroIdForTotalRamMb(totalRamMb)
    }

    var selectedDistro by rememberSaveable { mutableStateOf(recommendedDistro) }
    var selectedDE by rememberSaveable { mutableStateOf("xfce4") }
    var selectedWM by rememberSaveable { mutableStateOf("none") }
    var containerName by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf(DEFAULT_WIZARD_USERNAME) }
    // Optional install-time password: consumed by account provisioning
    // (user + root mirror inside the guest), then deleted from prefs.
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var installRecommends by rememberSaveable { mutableStateOf(false) }
    // Session identity mode chosen at creation time (sudo default).
    var selectedUserType by rememberSaveable { mutableStateOf(ContainerConfig.USER_TYPE_SUDO) }
    // Username the user had before switching to the root identity (auto-fill).
    var preRootUsername by rememberSaveable { mutableStateOf(DEFAULT_WIZARD_USERNAME) }
    val onUserTypeSelected = { type: String ->
        if (type == ContainerConfig.USER_TYPE_ROOT) {
            if (username != "root") preRootUsername = username
            username = "root"
        } else if (username == "root") {
            username = preRootUsername.ifBlank { DEFAULT_WIZARD_USERNAME }
        }
        selectedUserType = type
    }
    var selectedGuiMode by rememberSaveable {
        mutableStateOf(com.openvm.FeatureGates.defaultGuiMode(context))
    }
    // In-dialog install error (max containers reached / no image published).
    // UI policy: persistent dialog states, never Toasts / transient popups.
    var installError by remember { mutableStateOf<String?>(null) }

    // Live credential validation shown under the fields (no Toasts).
    val usernameError = if (selectedUserType == ContainerConfig.USER_TYPE_ROOT) {
        null
    } else {
        usernameValidationError(username)
    }
    val passwordError = when {
        password.isEmpty() -> null
        !GuestAccountManager.isAcceptablePassword(password) ->
            "Password cannot contain ':' or line breaks and must be at most 128 characters"
        password != confirmPassword -> "Passwords do not match"
        else -> null
    }
    val credentialsValid = usernameError == null && passwordError == null

    // Catalog-driven options for prebuilt install (what you published to GitHub)
    var catalogState by remember {
        mutableStateOf<CatalogUiState>(
            if (showAdvancedWizard) {
                CatalogUiState.Ready(
                ContainerImageCatalog.Manifest(1, null, emptyList(), null, emptySet())
            )
            } else {
                CatalogUiState.Loading
            }
        )
    }
    var catalogReloadToken by remember { mutableIntStateOf(0) }

    LaunchedEffect(showAdvancedWizard, catalogReloadToken) {
        if (showAdvancedWizard) return@LaunchedEffect
        catalogState = CatalogUiState.Loading
        catalogState = withContext(Dispatchers.IO) {
            try {
                CatalogUiState.Ready(ContainerImageCatalog.fetch())
            } catch (e: Exception) {
                CatalogUiState.Error(e.message ?: "Could not load image catalog")
            }
        }
    }

    // When catalog loads, keep RAM recommendation when published; else fall back safely
    LaunchedEffect(catalogState, recommendedDistro) {
        val ready = catalogState as? CatalogUiState.Ready ?: return@LaunchedEffect
        if (showAdvancedWizard) return@LaunchedEffect
        val distroIds = ContainerImageCatalog.availableDistroIds(ready.manifest)
        if (distroIds.isEmpty()) return@LaunchedEffect
        if (selectedDistro !in distroIds) {
            selectedDistro = pickDefaultDistroId(distroIds, recommendedDistro)
        }
        val deIds = ContainerImageCatalog.availableDesktopIds(ready.manifest, selectedDistro)
        if (deIds.isNotEmpty() && selectedDE !in deIds) {
            selectedDE = deIds.first()
            selectedWM = "none"
        }
    }

    val availableDistroOptions = remember(catalogState, showAdvancedWizard) {
        if (showAdvancedWizard) {
            // Legacy package install: published distros plus unpublished preview ids
            orderDistrosForPicker(legacyPackageInstallDistros)
        } else {
            val ready = catalogState as? CatalogUiState.Ready
            val ids = ready?.let { ContainerImageCatalog.availableDistroIds(it.manifest) }.orEmpty()
            // Alpine | Debian on first row; other catalog distros below
            catalogInstallableDistros(ids)
        }
    }

    val filteredDesktops = remember(selectedDistro, showAdvancedWizard, catalogState) {
        if (showAdvancedWizard) {
            if (selectedDistro == "ubuntu") {
                desktops.filter { it.id != "kde" && it.id != "hyprland" }
            } else {
                desktops.filter { it.id != "ubuntu-de" && it.id != "hyprland" }
            }
        } else {
            val ready = catalogState as? CatalogUiState.Ready
            val ids = ready?.let {
                ContainerImageCatalog.availableDesktopIds(it.manifest, selectedDistro)
            }.orEmpty()
            // published desktops + the Minimal (terminal-only) card when the
            // distro has a "minimal" image in the catalog
            desktopOptionsForCatalog(ids)
        }
    }

    val filteredWMs = remember(selectedDistro, showAdvancedWizard) {
        if (!showAdvancedWizard) {
            emptyList()
        } else {
            windowManagers.filter {
            if (it.id == "ubuntu-wm") selectedDistro == "ubuntu" else true
        }
        }
    }

    val onDistroSelected = { distroId: String ->
        selectedDistro = distroId
        if (showAdvancedWizard) {
            if (distroId == "ubuntu") {
                selectedDE = "ubuntu-de"
                selectedWM = "none"
            } else if (selectedDE == "ubuntu-de" || selectedDE == "hyprland" || selectedWM == "ubuntu-wm") {
                selectedDE = "xfce4"
                selectedWM = "none"
            }
        } else {
            // Prebuilt: pick first published DE for this distro
            val ready = catalogState as? CatalogUiState.Ready
            val deIds = ready?.let {
                ContainerImageCatalog.availableDesktopIds(it.manifest, distroId)
            }.orEmpty()
            selectedDE = deIds.firstOrNull() ?: "xfce4"
            selectedWM = "none"
        }
    }

    // Prebuilt path: RAM recommendation card in free space under the pickers.
    // Errors still take priority; legacy wizard keeps DE/WM blurbs.
    val infoTitleAndTextAndColor = remember(
        selectedDE,
        selectedWM,
        legacyPackageInstall,
        catalogState,
        availableDistroOptions,
        recommendedDistro,
    ) {
        val selectedOption = (desktops + windowManagers).find {
            it.id == (if (selectedWM != "none" && (selectedDE == "none" || selectedDE == "lxqt")) selectedWM else selectedDE)
        }
        when {
            !legacyPackageInstall && catalogState is CatalogUiState.Error -> {
                Triple(
                    "UNAVAILABLE",
                    (catalogState as CatalogUiState.Error).message,
                    Red
                )
            }
            !legacyPackageInstall &&
                catalogState is CatalogUiState.Ready &&
                availableDistroOptions.isEmpty() -> {
                Triple(
                    "UNAVAILABLE",
                    "No container images available right now. Please try again later.",
                    Red
                )
            }
            // Prebuilt: recommend distro only (RAM used for pick, not shown)
            !legacyPackageInstall -> {
                distroRamRecommendationCopy(recommendedDistro)
            }
            selectedOption != null -> {
                Triple(selectedOption.name.uppercase(), selectedOption.desc, selectedOption.color)
            }
            else -> {
                Triple(
                    "ENVIRONMENT INFO",
                    "Select an environment to see details.",
                    TextSecondary
                )
            }
        }
    }

    val containerManager = remember { ContainerManager(context) }

    val canInstall = (showAdvancedWizard || (
        catalogState is CatalogUiState.Ready &&
            availableDistroOptions.isNotEmpty() &&
            filteredDesktops.isNotEmpty()
        )) && (showAdvancedWizard || credentialsValid)

    // Prebuilt catalog path: resolve the download image (bytes + label) for
    // the selected distro + variant — label for the button, bytes for review.
    val downloadInfo = remember(catalogState, selectedDistro, selectedDE, showAdvancedWizard) {
        if (showAdvancedWizard) return@remember null
        val ready = catalogState as? CatalogUiState.Ready ?: return@remember null
        try {
            val image = ContainerImageCatalog.selectImage(
                ready.manifest,
                preferredDistro = selectedDistro,
                preferredDesktop = selectedDE
            )
            if (image.sizeBytes > 0) {
                image.sizeBytes to InstallCardProgress.formatDownloadSize(image.sizeBytes, 0L)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }
    val downloadSizeLabel = downloadInfo?.second

    // Distro cards show the smallest terminal-only image size ("Minimal 4 MB").
    val minimalSizeByDistro = remember(catalogState, showAdvancedWizard) {
        if (showAdvancedWizard) {
            emptyMap()
        } else {
            (catalogState as? CatalogUiState.Ready)?.manifest?.let {
                minimalSizeLabelsForCatalog(it)
            } ?: emptyMap()
        }
    }

    // Variant chips for the variant step (prebuilt wizard): real sizes from
    // the catalog, unpublished desktops render disabled.
    val variantOptions = remember(catalogState, selectedDistro, showAdvancedWizard) {
        if (showAdvancedWizard) {
            emptyList()
        } else {
            variantOptionsForCatalog(
                (catalogState as? CatalogUiState.Ready)?.manifest,
                selectedDistro
            )
        }
    }

    // Review-step data: identity mapping + resolved account fields.
    val reviewIdentityMode = when (selectedUserType) {
        ContainerConfig.USER_TYPE_ROOT -> IdentityMode.Root
        ContainerConfig.USER_TYPE_USER -> IdentityMode.Restricted
        else -> IdentityMode.Regular
    }
    val reviewDistroOption = availableDistroOptions.find { it.id == selectedDistro }
    val reviewUsername = when {
        selectedUserType == ContainerConfig.USER_TYPE_ROOT -> "root"
        else -> username.trim().takeIf { it.isNotEmpty() } ?: DEFAULT_WIZARD_USERNAME
    }

    // Per-step gating for the Next button (the final Install uses canInstall).
    val canProceed = when {
        showAdvancedWizard -> true
        currentStep == 0 -> catalogState is CatalogUiState.Ready &&
            availableDistroOptions.isNotEmpty() &&
            availableDistroOptions.any { it.id == selectedDistro }
        currentStep == 1 -> filteredDesktops.isNotEmpty() &&
            filteredDesktops.any { it.id == selectedDE }
        currentStep == 2 -> credentialsValid
        else -> true
    }

    val installContainer = {
        if (!showAdvancedWizard && !canInstall) {
            installError = "No published image for this selection. Try again later."
        } else if (!credentialsValid) {
            installError = passwordError
                ?: "Please fix the highlighted credential fields and try again."
        } else {
            val customName = if (showAdvancedWizard) {
                containerName.trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
            // Root identity mode pins the stored username to root; other modes
            // keep the wizard value (prebuilt path defaults to the image user).
            val finalUsername = when {
                selectedUserType == ContainerConfig.USER_TYPE_ROOT -> "root"
                else -> username.trim().takeIf { it.isNotEmpty() } ?: DEFAULT_WIZARD_USERNAME
            }
            // Prebuilt: use selected distro/DE from catalog so Bootstrap fetches the right image
            val de = selectedDE
            val wm = if (showAdvancedWizard) selectedWM else "none"
            val recommends = if (showAdvancedWizard) installRecommends else false

            val config = containerManager.createNewContainer(
                distro = selectedDistro,
                de = de,
                wm = wm,
                software = emptyList(),
                username = finalUsername,
                // Explicit non-root name wins over image-baked accounts during
                // provisioning (adoption is skipped for an explicit choice).
                defaultUser = finalUsername.takeIf { it != "root" },
                customName = customName,
                installRecommends = recommends,
                guiMode = if (waylandEnabled) selectedGuiMode else "x11",
                userType = selectedUserType
            )

            if (containerManager.addContainer(config)) {
                // Hand the optional install-time password to account provisioning:
                // provisionGuestAccounts applies it to the user + root mirror
                // inside the guest, then deletes this pref.
                if (password.isNotEmpty() &&
                    selectedUserType != ContainerConfig.USER_TYPE_ROOT &&
                    GuestAccountManager.isAcceptablePassword(password)
                ) {
                    try {
                        // Sealed to the device ML-KEM-768 keyring (FIPS 203)
                        // before it ever touches persistent storage; falls
                        // back to the legacy plaintext pref only when the PQ
                        // engine is unavailable on this device.
                        GuestPasswordVault.store(context, config.id, password)
                    } catch (_: Exception) {
                    }
                }
                onContainerCreated(config)
                onDismiss()
            } else {
                installError =
                    "Maximum environments reached (20). Delete an environment and try again."
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // Never overlap the system status/navigation bars (edge-to-edge).
                    .systemBarsPadding()
                    // Keep text fields visible when the soft keyboard is open.
                    .imePadding()
                    .padding(16.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Brand tick — echoes the Mission Control header.
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .background(
                                    MaterialTheme.colorScheme.primary,
                                    RoundedCornerShape(3.dp)
                                )
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "New environment",
                            color = MaterialTheme.colorScheme.onBackground,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = DisplayFamily,
                            letterSpacing = 0.3.sp,
                            modifier = Modifier.padding(bottom = 2.dp)
                        )
                    }
                    Text(
                        text = when {
                            showAdvancedWizard && currentStep == 1 -> "Name and user settings"
                            legacyPackageInstall -> "Legacy package install enabled"
                            else -> "Step ${currentStep + 1} of $wizardSteps — " + when (currentStep) {
                                0 -> "Choose a distribution"
                                1 -> "Choose a variant"
                                2 -> "Set up your account"
                                else -> "Review and install"
                            }
                        },
                        color = TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = MonoFamily,
                        letterSpacing = 0.3.sp
                    )
                }

                installError?.let { message ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF2A1515))
                            .border(BorderStroke(1.dp, Red), RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "Cannot create environment",
                            color = Red,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            fontFamily = DisplayFamily
                        )
                        Text(
                            text = message,
                            color = TextSecondary,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Default,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }

                StepIndicator(currentStep = currentStep, stepsCount = wizardSteps)

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    when (currentStep) {
                        0 -> Step1Content(
                            selectedDistro = selectedDistro,
                            onDistroSelected = onDistroSelected,
                            selectedDE = selectedDE,
                            onDESelected = { deId ->
                                if (selectedDE != deId) {
                                    selectedDE = deId
                                    if (selectedDE == "lxqt") {
                                        selectedWM = "openbox"
                                    } else {
                                        selectedWM = "none"
                                    }
                                }
                            },
                            availableDistros = availableDistroOptions,
                            filteredDesktops = filteredDesktops,
                            selectedWM = selectedWM,
                            onWMSelected = { wmId ->
                                selectedWM = if (selectedWM == wmId) "none" else wmId
                                if (selectedWM != "none") {
                                    if (selectedDE != "lxqt" && selectedDE != "none") {
                                        selectedDE = "none"
                                    }
                                }
                                if (selectedWM == "none" && selectedDE == "none") {
                                    selectedWM = wmId
                                }
                            },
                            filteredWMs = filteredWMs,
                            selectedGuiMode = selectedGuiMode,
                            onGuiModeSelected = { selectedGuiMode = it },
                            infoTitle = infoTitleAndTextAndColor.first,
                            infoText = infoTitleAndTextAndColor.second,
                            infoColor = infoTitleAndTextAndColor.third,
                            toggleHidden = toggleHidden,
                            showWindowManagers = showAdvancedWizard,
                            catalogLoading = !showAdvancedWizard && catalogState is CatalogUiState.Loading,
                            catalogError = (catalogState as? CatalogUiState.Error)?.message,
                            catalogMode = !showAdvancedWizard,
                            recommendedDistroId = recommendedDistro,
                            onRetryCatalog = {
                                if (!showAdvancedWizard) catalogReloadToken++
                            },
                            // Prebuilt 4-step wizard: distro step only — variants
                            // get their own step, credentials the account step.
                            showDesktopSection = showAdvancedWizard,
                            minimalSizeByDistro = minimalSizeByDistro
                        )
                        1 -> if (showAdvancedWizard) {
                            Step2Content(
                                containerName = containerName,
                                onContainerNameChanged = { containerName = it },
                                username = username,
                                onUsernameChanged = { username = it },
                                installRecommends = installRecommends,
                                onInstallRecommendsChanged = { installRecommends = it },
                                distroColor = Color(ContainerConfig.distroColor(selectedDistro)),
                                userType = selectedUserType,
                                onUserTypeSelected = onUserTypeSelected
                            )
                        } else {
                            VariantStepContent(
                                variants = variantOptions,
                                selectedVariant = selectedDE,
                                onVariantSelected = { variantId ->
                                    if (selectedDE != variantId) {
                                        selectedDE = variantId
                                    }
                                    selectedWM = "none"
                                },
                                catalogLoading = catalogState is CatalogUiState.Loading,
                                distroColor = Color(ContainerConfig.distroColor(selectedDistro))
                            )
                        }
                        2 -> AccountStepContent(
                            selectedUserType = selectedUserType,
                            onUserTypeSelected = onUserTypeSelected,
                            username = username,
                            onUsernameChanged = { username = it },
                            password = password,
                            onPasswordChanged = { password = it },
                            confirmPassword = confirmPassword,
                            onConfirmPasswordChanged = { confirmPassword = it },
                            usernameError = usernameError,
                            passwordError = passwordError,
                            distroColor = Color(ContainerConfig.distroColor(selectedDistro))
                        )
                        3 -> ReviewStepContent(
                            distroOption = reviewDistroOption,
                            variantLabel = variantLabelFor(selectedDE),
                            downloadSizeLabel = downloadSizeLabel,
                            downloadSizeBytes = downloadInfo?.first ?: 0L,
                            username = reviewUsername,
                            displayName = "",
                            hostname = "",
                            shell = "/bin/bash",
                            identityMode = reviewIdentityMode,
                            passwordSet = password.isNotEmpty() &&
                                selectedUserType != ContainerConfig.USER_TYPE_ROOT &&
                                passwordError == null,
                            distroColor = Color(ContainerConfig.distroColor(selectedDistro))
                        )
                        else -> {}
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Square dismiss / back control on the left
                    if (currentStep == 0) {
                        OutlinedButton(
                            onClick = {
                                view.performClickHaptic()
                                onDismiss()
                            },
                            modifier = Modifier.size(48.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(0.dp),
                            border = BorderStroke(1.dp, Red),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Red)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Cancel",
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                view.performClickHaptic()
                                currentStep -= 1
                            },
                            modifier = Modifier.size(48.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(0.dp),
                            border = BorderStroke(1.dp, StrokeDark),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    val primaryLabel = when {
                        currentStep < maxStep -> "Next"
                        downloadSizeLabel != null -> "Download & install ($downloadSizeLabel)"
                        !showAdvancedWizard -> "Download & install"
                        else -> "Install"
                    }

                    Button(
                        onClick = {
                            view.performClickHaptic()
                            installError = null
                            if (currentStep < maxStep) {
                                currentStep += 1
                            } else {
                                installContainer()
                            }
                        },
                        enabled = if (currentStep < maxStep) canProceed else canInstall,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = TextOnAccent
                        )
                    ) {
                        Text(
                            text = primaryLabel,
                            fontSize = if (downloadSizeLabel != null && currentStep >= maxStep) 12.sp else 13.sp,
                            fontFamily = DisplayFamily,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.2.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
