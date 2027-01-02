package com.openvm.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.preference.PreferenceManager
import com.openvm.FeatureGates
import com.openvm.ui.theme.Magenta

/**
 * Settings tab — a category menu. Each category opens its own full-screen
 * page (back arrow, slide transition); the deeper sections (Output,
 * Keyboard, Pointer, …) keep opening their dedicated pages through
 * [onConfigureClick]. System back pops one level.
 */
@Composable
fun SettingsScreen(
    onThemeChange: (String) -> Unit,
    currentTheme: String,
    isDarkTheme: Boolean,
    onConfigureClick: (String) -> Unit,
    onShowLearnMore: () -> Unit = {},
    onCoverBottomNav: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val sharedPrefs = remember { PreferenceManager.getDefaultSharedPreferences(context) }

    val accentHex = remember { sharedPrefs.getString("openvm_accent", "#00E5A0") ?: "#00E5A0" }
    var selectedAccentHex by remember { mutableStateOf(accentHex) }
    val accentColor = remember(selectedAccentHex) {
        try {
            Color(android.graphics.Color.parseColor(selectedAccentHex))
        } catch (e: Exception) {
            Magenta
        }
    }

    var isStorageGranted by remember {
        mutableStateOf(
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                android.os.Environment.isExternalStorageManager()
            } else {
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }
        )
    }

    var isNotificationGranted by remember {
        mutableStateOf(
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }

    var showFeedbackSheet by remember { mutableStateOf(false) }
    var showDiagnosticsPage by remember { mutableStateOf(false) }

    // Which category page is open (null = category list). Survives rotation.
    var openCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    val openCategory = SettingsCategory.fromId(openCategoryId)
    BackHandler(enabled = openCategory != null) { openCategoryId = null }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isStorageGranted = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    android.os.Environment.isExternalStorageManager()
                } else {
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        context,
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                }

                isNotificationGranted = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        context,
                        android.Manifest.permission.POST_NOTIFICATIONS
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = openCategory,
            transitionSpec = {
                if (targetState != null) {
                    // Opening a category: the page slides in from the right.
                    (slideInHorizontally(initialOffsetX = { it / 4 }) + fadeIn()) togetherWith
                        (slideOutHorizontally(targetOffsetX = { -it / 6 }) + fadeOut())
                } else {
                    // Back: the page slides out to the right, the list returns.
                    (slideInHorizontally(initialOffsetX = { -it / 6 }) + fadeIn()) togetherWith
                        (slideOutHorizontally(targetOffsetX = { it / 4 }) + fadeOut())
                }
            },
            modifier = Modifier.fillMaxSize(),
            label = "settingsCategory"
        ) { category ->
            Box(modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp)) {
                if (category == null) {
                    SettingsCategoryListPage(
                        accentColor = accentColor,
                        isDarkTheme = isDarkTheme,
                        onOpen = { openCategoryId = it.id }
                    )
                } else {
                    SettingsPageScaffold(
                        title = category.title,
                        subtitle = category.kicker,
                        onBack = { openCategoryId = null },
                        accentColor = accentColor
                    ) {
                        when (category) {
                            SettingsCategory.APPEARANCE -> AppearanceSettingsPage(
                                currentTheme = currentTheme,
                                onThemeChange = onThemeChange,
                                isDarkTheme = isDarkTheme,
                                selectedAccentHex = selectedAccentHex,
                                onSelectedAccentHexChange = { selectedAccentHex = it },
                                accentColor = accentColor,
                                sharedPrefs = sharedPrefs
                            )
                            SettingsCategory.DISPLAY -> DisplayDesktopSettingsPage(
                                isDarkTheme = isDarkTheme,
                                experimentalVisible = FeatureGates.experimentalSettingsVisible(),
                                onOpenSection = onConfigureClick
                            )
                            SettingsCategory.INPUT -> InputSettingsPage(
                                isDarkTheme = isDarkTheme,
                                onOpenSection = onConfigureClick
                            )
                            SettingsCategory.DATA -> DataPermissionsSettingsPage(
                                context = context,
                                isStorageGranted = isStorageGranted,
                                isNotificationGranted = isNotificationGranted,
                                accentColor = accentColor,
                                isDarkTheme = isDarkTheme
                            )
                            SettingsCategory.SECURITY -> SecuritySettingsPage(
                                isDarkTheme = isDarkTheme,
                                onOpenSection = onConfigureClick
                            )
                            SettingsCategory.HELP -> HelpAboutSettingsPage(
                                context = context,
                                isDarkTheme = isDarkTheme,
                                onDiagnostics = { showDiagnosticsPage = true },
                                onLearnMore = onShowLearnMore,
                                onFeedback = { showFeedbackSheet = true }
                            )
                        }
                    }
                }
            }
        }

        if (showDiagnosticsPage) {
            DiagnosticsSettingsScreen(
                isDarkTheme = isDarkTheme,
                accentColor = accentColor,
                onDismiss = { showDiagnosticsPage = false },
                onCoverBottomNav = onCoverBottomNav
            )
        }

        if (showFeedbackSheet) {
            com.openvm.ui.sheets.FeedbackAndSuggestionsSheet(
                onDismiss = { showFeedbackSheet = false },
                isDarkTheme = isDarkTheme,
                onSubmitted = {
                    // Keep home strip hidden if user submits from Settings instead.
                    com.openvm.util.HomeFeedbackStripPrefs.markStripDismissed(context)
                }
            )
        }
    }
}
