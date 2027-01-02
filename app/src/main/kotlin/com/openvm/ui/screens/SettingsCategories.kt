package com.openvm.ui.screens

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DisplaySettings
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.LegalDocuments
import com.openvm.LinuxIsolation
import com.openvm.ui.theme.DisplayFamily
import com.openvm.ui.theme.MonoFamily
import com.openvm.ui.utils.performClickHaptic

/**
 * Settings root categories. Each one opens its own full-screen page (its own
 * header, back navigation and slide transition) so the settings are grouped
 * instead of one long scroll.
 */
internal enum class SettingsCategory(
    val id: String,
    val title: String,
    val subtitle: String,
    /** Short mono kicker shown under the page title. */
    val kicker: String,
    val icon: ImageVector
) {
    APPEARANCE(
        "appearance",
        "Appearance",
        "Theme, accent color",
        "THEME · COLOR",
        Icons.Filled.Palette
    ),
    DISPLAY(
        "display",
        "Display & desktop",
        "Output resolution and scale, Big Screen (scrcpy), experimental tweaks",
        "OUTPUT · BIG SCREEN · EXPERIMENTAL",
        Icons.Filled.DisplaySettings
    ),
    INPUT(
        "input",
        "Keyboard & input",
        "Shortcut bar, software keyboard, pointer, clipboard",
        "KEYBOARD · POINTER · CLIPBOARD",
        Icons.Filled.Keyboard
    ),
    DATA(
        "data",
        "Data & permissions",
        "Phone storage mount, keep-alive, battery, notifications",
        "STORAGE · PERMISSIONS",
        Icons.Filled.Folder
    ),
    SECURITY(
        "security",
        "Security",
        "Post-quantum cryptography status, device keyring",
        "POST-QUANTUM",
        Icons.Filled.Shield
    ),
    HELP(
        "help",
        "Help & about",
        "Diagnostics, learn more, feedback, version",
        "DIAGNOSTICS · VERSION",
        Icons.Filled.Info
    );

    companion object {
        fun fromId(id: String?): SettingsCategory? = entries.firstOrNull { it.id == id }
    }
}

/** Root page: one card per category, tapping opens the category page. */
@Composable
internal fun SettingsCategoryListPage(
    accentColor: Color,
    isDarkTheme: Boolean,
    onOpen: (SettingsCategory) -> Unit
) {
    val view = LocalView.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        SettingsSectionLabel("SETTINGS")
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                SettingsCategory.entries.forEachIndexed { index, category ->
                    SettingsCategoryRow(
                        category = category,
                        accentColor = accentColor,
                        isDarkTheme = isDarkTheme,
                        showDivider = index < SettingsCategory.entries.lastIndex,
                        onClick = {
                            view.performClickHaptic()
                            onOpen(category)
                        }
                    )
                }
            }
        }
        Text(
            text = "Each category opens its own page. Changes apply immediately.",
            fontFamily = FontFamily.Default,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 16.dp)
        )
    }
}

@Composable
private fun SettingsCategoryRow(
    category: SettingsCategory,
    accentColor: Color,
    isDarkTheme: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Rounded icon tile — same chassis language as the environment cards.
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accentColor.copy(alpha = if (isDarkTheme) 0.18f else 0.12f))
                    .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = category.icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = category.title,
                    fontFamily = FontFamily.Default,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = category.subtitle,
                    fontFamily = FontFamily.Default,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
            Text(
                text = "›",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(settingsRowDividerColor(isDarkTheme))
            )
        }
    }
}

/**
 * Full-screen page chrome for a category: back arrow + title + short kicker,
 * then scrollable content. Mirrors the dedicated section pages.
 */
@Composable
internal fun SettingsPageScaffold(
    title: String,
    subtitle: String?,
    onBack: () -> Unit,
    accentColor: Color,
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    view.performClickHaptic()
                    onBack()
                },
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .border(
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                        RoundedCornerShape(12.dp)
                    )
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to settings",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontFamily = DisplayFamily,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.3.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        fontFamily = MonoFamily,
                        fontSize = 10.sp,
                        letterSpacing = 0.3.sp,
                        color = accentColor
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        content()
    }
}

/** Appearance page: theme + accent (the existing section, now on its own page). */
@Composable
internal fun AppearanceSettingsPage(
    currentTheme: String,
    onThemeChange: (String) -> Unit,
    isDarkTheme: Boolean,
    selectedAccentHex: String,
    onSelectedAccentHexChange: (String) -> Unit,
    accentColor: Color,
    sharedPrefs: android.content.SharedPreferences
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        ThemeAppearanceSection(
            currentTheme = currentTheme,
            onThemeChange = onThemeChange,
            isDarkTheme = isDarkTheme,
            selectedAccentHex = selectedAccentHex,
            onSelectedAccentHexChange = onSelectedAccentHexChange,
            accentColor = accentColor,
            sharedPrefs = sharedPrefs
        )
    }
}

/** Display & desktop page: rows into the existing dedicated section pages. */
@Composable
internal fun DisplayDesktopSettingsPage(
    isDarkTheme: Boolean,
    experimentalVisible: Boolean,
    onOpenSection: (section: String) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsSectionLabel("DISPLAY")
        SettingsGroupCard {
            SettingsNavRow(
                title = "Output",
                subtitle = "Resolution, scale, orientation",
                onClick = { onOpenSection("output") },
                isDarkTheme = isDarkTheme
            )
        }
        SettingsSectionLabel("DESKTOP")
        SettingsGroupCard {
            SettingsNavRow(
                title = "Big Screen (scrcpy)",
                subtitle = "Use desktop on a PC over USB/Wi‑Fi",
                onClick = { onOpenSection("big_screen") },
                isDarkTheme = isDarkTheme
            )
            if (experimentalVisible) {
                SettingsNavRow(
                    title = "Experimental",
                    subtitle = "Wayland tools and performance improvement tweaks",
                    onClick = { onOpenSection("experimental") },
                    showDivider = false,
                    isDarkTheme = isDarkTheme
                )
            }
        }
    }
}

/** Keyboard & input page: keyboard, pointer, clipboard / secondary display. */
@Composable
internal fun InputSettingsPage(
    isDarkTheme: Boolean,
    onOpenSection: (section: String) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsSectionLabel("INPUT")
        SettingsGroupCard {
            SettingsNavRow(
                title = "Keyboard",
                subtitle = "Software keyboard, shortcut bar rows, scancodes",
                onClick = { onOpenSection("keyboard") },
                isDarkTheme = isDarkTheme
            )
            SettingsNavRow(
                title = "Pointer",
                subtitle = "Touch, trackpad, mouse, stylus",
                onClick = { onOpenSection("pointer") },
                isDarkTheme = isDarkTheme
            )
            SettingsNavRow(
                title = "Clipboard & secondary display",
                subtitle = "Clipboard sync and per-display preferences",
                onClick = { onOpenSection("other") },
                showDivider = false,
                isDarkTheme = isDarkTheme
            )
        }
    }
}

/** Data & permissions page: phone storage mount + permissions center. */
@Composable
internal fun DataPermissionsSettingsPage(
    context: Context,
    isStorageGranted: Boolean,
    isNotificationGranted: Boolean,
    accentColor: Color,
    isDarkTheme: Boolean
) {
    var bindPhoneStorage by remember {
        mutableStateOf(LinuxIsolation.isBindPrefEnabled(context))
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsSectionLabel("DATA")
        SettingsGroupCard {
            SettingsSwitchRow(
                title = "Mount phone storage in Linux",
                subtitle = if (bindPhoneStorage && isStorageGranted) {
                    "On — Linux can read photos and downloads at /sdcard. Software you install inside can too."
                } else if (bindPhoneStorage) {
                    "On, but storage access is off — nothing is mounted right now."
                } else {
                    "Off — Linux cannot see phone files. Needed separately from backups."
                },
                checked = bindPhoneStorage,
                onCheckedChange = { enabled ->
                    LinuxIsolation.setBindPhoneStorage(context, enabled)
                    bindPhoneStorage = enabled
                },
                isDarkTheme = isDarkTheme
            )
        }
        SettingsSectionLabel("PERMISSIONS")
        SettingsGroupCard {
            PermissionsCenterSection(
                context = context,
                isNotificationGranted = isNotificationGranted,
                accentColor = accentColor,
                isDarkTheme = isDarkTheme
            )
        }
    }
}

/** Security page: post-quantum cryptography status + device keyring. */
@Composable
internal fun SecuritySettingsPage(
    isDarkTheme: Boolean,
    onOpenSection: (section: String) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsSectionLabel("SECURITY")
        SettingsGroupCard {
            SettingsNavRow(
                title = "Post-Quantum Security",
                subtitle = "NIST-standardized cryptography status and device keyring",
                onClick = { onOpenSection("pq_security") },
                showDivider = false,
                isDarkTheme = isDarkTheme
            )
        }
    }
}

/** Help & about page: diagnostics, learn more, feedback, version block. */
@Composable
internal fun HelpAboutSettingsPage(
    context: Context,
    isDarkTheme: Boolean,
    onDiagnostics: () -> Unit,
    onLearnMore: () -> Unit,
    onFeedback: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsSectionLabel("HELP")
        SettingsGroupCard {
            SettingsNavRow(
                title = LegalDocuments.SETTINGS_PAGE_TITLE,
                subtitle = LegalDocuments.SETTINGS_PAGE_SUBTITLE,
                onClick = onDiagnostics,
                isDarkTheme = isDarkTheme
            )
            SettingsNavRow(
                title = "Learn more",
                subtitle = "Containers, desktop, terminal basics",
                onClick = onLearnMore,
                isDarkTheme = isDarkTheme
            )
            SettingsNavRow(
                title = "Feedback & suggestions",
                subtitle = "Rate the app or request a feature",
                onClick = onFeedback,
                showDivider = false,
                isDarkTheme = isDarkTheme
            )
        }
        SettingsSectionLabel("ABOUT")
        SettingsGroupCard {
            val versionName = remember {
                try {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
                } catch (_: Exception) {
                    "1.0"
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp)
            ) {
                Text(
                    text = "OpenVM",
                    fontFamily = FontFamily.Default,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Rootless Linux desktop on Android",
                    fontFamily = FontFamily.Default,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 1.dp)
                )
                Text(
                    text = "v$versionName",
                    fontFamily = MonoFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}
