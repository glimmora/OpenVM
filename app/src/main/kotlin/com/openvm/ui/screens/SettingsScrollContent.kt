package com.openvm.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Context
import android.content.SharedPreferences
import com.openvm.FeatureGates
import com.openvm.LegalDocuments
import com.openvm.LinuxIsolation
import com.openvm.ui.theme.*

@Composable
internal fun SettingsScrollContent(
    context: Context,
    sharedPrefs: SharedPreferences,
    onBackupClick: () -> Unit,
    onRestoreClick: () -> Unit,
    isBackupRestoreRunning: Boolean,
    backupRestoreProgress: Float,
    backupRestoreMessage: String,
    isStorageGranted: Boolean,
    isNotificationGranted: Boolean,
    currentTheme: String,
    onThemeChange: (String) -> Unit,
    isDarkTheme: Boolean,
    selectedAccentHex: String,
    onSelectedAccentHexChange: (String) -> Unit,
    accentColor: Color,
    textPrimaryColor: Color,
    textSecondaryColor: Color,
    dividerColor: Color,
    strokeColor: Color,
    onConfigureClick: (String) -> Unit,
    onShowLearnMore: () -> Unit,
    onShowDiagnostics: () -> Unit,
    onFeedbackClick: () -> Unit = {},
) {
    // —— Appearance (theme + accent) — UI matches themesettings.html mockup ——
    ThemeAppearanceSection(
        currentTheme = currentTheme,
        onThemeChange = onThemeChange,
        isDarkTheme = isDarkTheme,
        selectedAccentHex = selectedAccentHex,
        onSelectedAccentHexChange = onSelectedAccentHexChange,
        accentColor = accentColor,
        sharedPrefs = sharedPrefs
    )

    // —— Desktop & input ——
    SettingsSectionLabel("DESKTOP & INPUT")
    SettingsGroupCard {
        SettingsNavRow(
            title = "Output",
            subtitle = "Resolution, scale, orientation",
            onClick = { onConfigureClick("output") },
            isDarkTheme = isDarkTheme
        )
        SettingsNavRow(
            title = "Keyboard",
            subtitle = "Software keyboard & shortcuts",
            onClick = { onConfigureClick("keyboard") },
            isDarkTheme = isDarkTheme
        )
        SettingsNavRow(
            title = "Pointer",
            subtitle = "Touch, trackpad, mouse, stylus",
            onClick = { onConfigureClick("pointer") },
            isDarkTheme = isDarkTheme
        )
        SettingsNavRow(
            title = "Other",
            subtitle = "Clipboard & secondary display",
            onClick = { onConfigureClick("other") },
            isDarkTheme = isDarkTheme
        )
        SettingsNavRow(
            title = "Big Screen (scrcpy)",
            subtitle = "Use desktop on a PC over USB/Wi‑Fi",
            onClick = { onConfigureClick("big_screen") },
            showDivider = true,
            isDarkTheme = isDarkTheme
        )
        // Wayland / tawcroot
        if (FeatureGates.experimentalSettingsVisible()) {
            SettingsNavRow(
                title = "Experimental",
                subtitle = "Wayland tools and performance improvement tweaks",
                onClick = { onConfigureClick("experimental") },
                showDivider = false,
                isDarkTheme = isDarkTheme
            )
        }
    }

    // —— Data & permissions ——
    SettingsSectionLabel("DATA & PERMISSIONS")
    SettingsGroupCard {
        Text(
            text = "Import / export environment",
            fontFamily = FontFamily.Default,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
        )
        Text(
            text = "Backups are portable .ovbk files picked with the Android file picker. They can contain SSH keys, browser data, and shell history. Set a password when you back up if you want them encrypted.",
            fontFamily = FontFamily.Default,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
                OutlinedButton(
                    onClick = onBackupClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, dividerColor),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFF68B2A0)
                    )
                ) {
                    Text(
                        text = "Backup",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                OutlinedButton(
                    onClick = onRestoreClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, dividerColor),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFF68B2A0)
                    )
                ) {
                    Text(
                        text = "Restore",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            if (isBackupRestoreRunning) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    LinearProgressIndicator(
                        progress = { backupRestoreProgress },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                    if (backupRestoreMessage.isNotEmpty()) {
                        Text(
                            text = backupRestoreMessage,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        HorizontalDivider(
            thickness = 0.5.dp,
            color = settingsRowDividerColor(isDarkTheme),
            modifier = Modifier.padding(top = 10.dp)
        )
        var bindPhoneStorage by remember {
            mutableStateOf(LinuxIsolation.isBindPrefEnabled(context))
        }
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
        // Permissions center: keep-alive toggle, battery-optimization exemption and
        // notification permission (storage permission rows are gone — SAF only).
        PermissionsCenterSection(
            context = context,
            isNotificationGranted = isNotificationGranted,
            accentColor = accentColor,
            isDarkTheme = isDarkTheme
        )
    }

    // —— Security ——
    SettingsSectionLabel("SECURITY")
    SettingsGroupCard {
        SettingsNavRow(
            title = "Post-Quantum Security",
            subtitle = "NIST-standardized cryptography status and device keyring",
            onClick = { onConfigureClick("pq_security") },
            showDivider = false,
            isDarkTheme = isDarkTheme,
            trailing = {
                Icon(
                    Icons.Filled.Shield,
                    contentDescription = null,
                    tint = textSecondaryColor,
                    modifier = Modifier.size(16.dp)
                )
            }
        )
    }

    // —— Help & about ——
    SettingsSectionLabel("HELP & ABOUT")
    SettingsGroupCard {
        SettingsNavRow(
            title = LegalDocuments.SETTINGS_PAGE_TITLE,
            subtitle = LegalDocuments.SETTINGS_PAGE_SUBTITLE,
            onClick = onShowDiagnostics,
            isDarkTheme = isDarkTheme
        )
        SettingsNavRow(
            title = "Learn more",
            subtitle = "Containers, desktop, terminal basics",
            onClick = onShowLearnMore,
            isDarkTheme = isDarkTheme
        )
        SettingsNavRow(
            title = "Feedback & suggestions",
            subtitle = "Rate the app or request a feature",
            onClick = onFeedbackClick,
            isDarkTheme = isDarkTheme
        )

        val versionName = remember {
            try {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
            } catch (_: Exception) {
                "1.0"
            }
        }
        val versionTapInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp)
        ) {
            Text(
                text = "About",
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
                fontFamily = FontFamily.Default,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }

    Spacer(modifier = Modifier.height(16.dp))
}
