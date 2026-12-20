package com.openvm.ui.screens

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openvm.SessionKeepAlivePrefs

/**
 * Permissions center — everything OpenVM asks from the OS, in one place.
 *
 * - "Keep sessions running in background": the `session_keep_alive` preference
 *   that lets terminal/desktop sessions survive swiping the app away.
 * - "Ignore battery optimizations": Doze exemption so long installs and
 *   background sessions keep running with the screen off.
 * - "Notifications": the POST_NOTIFICATIONS runtime permission plus the system
 *   master toggle, needed for install progress and the session notification.
 *
 * Rows use the shared [SettingsSwitchRow] / [PermissionRowItem] helpers so the
 * section matches the rest of the settings screen.
 */
@Composable
internal fun PermissionsCenterSection(
    context: Context,
    isNotificationGranted: Boolean,
    accentColor: Color,
    isDarkTheme: Boolean
) {
    var keepAliveEnabled by remember {
        mutableStateOf(SessionKeepAlivePrefs.isKeepAliveEnabled(context))
    }
    var batteryIgnored by remember {
        mutableStateOf(isIgnoringBatteryOptimizations(context))
    }
    var notificationsMasterEnabled by remember {
        mutableStateOf(areNotificationsEnabledInSystem(context))
    }
    // System-settings launch failures: native dialog (UI policy: no toasts).
    var openSettingsError by remember { mutableStateOf<String?>(null) }

    // Re-read status chips when the user comes back from the system settings
    // screens (same pattern as the SettingsScreen ON_RESUME refresh).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryIgnored = isIgnoringBatteryOptimizations(context)
                notificationsMasterEnabled = areNotificationsEnabledInSystem(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    SettingsSwitchRow(
        title = "Keep sessions running in background",
        subtitle = "Sessions keep running after you leave the app (persistent notification)",
        checked = keepAliveEnabled,
        onCheckedChange = { enabled ->
            SessionKeepAlivePrefs.setKeepAliveEnabled(context, enabled)
            keepAliveEnabled = enabled
        },
        showDivider = true,
        isDarkTheme = isDarkTheme
    )
    PermissionRowItem(
        title = "Ignore battery optimizations",
        subtitle = "Needed for long installs with the screen off",
        granted = batteryIgnored,
        onGrantClick = { requestIgnoreBatteryOptimizations(context) { openSettingsError = it } },
        onRevokeClick = { openBatteryOptimizationSettings(context) { openSettingsError = it } },
        accentColor = accentColor,
        showDivider = true,
        isDarkTheme = isDarkTheme
    )
    PermissionRowItem(
        title = "Notifications",
        subtitle = "Background & terminal status",
        granted = isNotificationGranted && notificationsMasterEnabled,
        onGrantClick = { requestPostNotifications(context) { openSettingsError = it } },
        onRevokeClick = { openAppNotificationSettings(context) { openSettingsError = it } },
        accentColor = accentColor,
        showDivider = false,
        isDarkTheme = isDarkTheme
    )

    openSettingsError?.let { message ->
        AlertDialog(
            onDismissRequest = { openSettingsError = null },
            title = { Text("Settings") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { openSettingsError = null }) {
                    Text("OK")
                }
            }
        )
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean = try {
    val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
    pm.isIgnoringBatteryOptimizations(context.packageName)
} catch (_: Exception) {
    false
}

private fun areNotificationsEnabledInSystem(context: Context): Boolean = try {
    NotificationManagerCompat.from(context.applicationContext).areNotificationsEnabled()
} catch (_: Exception) {
    true
}

/** Direct "allow ignore?" dialog for this app (needs the manifest permission). */
private fun requestIgnoreBatteryOptimizations(
    context: Context,
    onError: (String) -> Unit
) {
    try {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // Not every ROM ships the request dialog — fall back to the list.
        openBatteryOptimizationSettings(context, onError)
    } catch (_: Exception) {
        onError("Could not open battery optimization settings")
    }
}

/** Battery-optimization list so the user can grant or revoke manually. */
private fun openBatteryOptimizationSettings(
    context: Context,
    onError: (String) -> Unit
) {
    try {
        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    } catch (_: Exception) {
        onError("Could not open battery optimization settings")
    }
}

/** Same runtime request the install flow uses (request code 1002, Android 13+). */
private fun requestPostNotifications(context: Context, onError: (String) -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val activity = context as? Activity
        if (activity != null) {
            ActivityCompat.requestPermissions(
                activity,
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                1002
            )
            return
        }
    }
    // Pre-13 (auto-granted runtime permission) or no Activity context: the only
    // remaining switch is the system master toggle — jump straight to it.
    openAppNotificationSettings(context, onError)
}

private fun openAppNotificationSettings(context: Context, onError: (String) -> Unit) {
    try {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        onError("Could not open notification settings")
    }
}
