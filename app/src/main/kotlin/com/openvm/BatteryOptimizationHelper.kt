package com.openvm

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

/**
 * Battery-optimization exemption helper (audit I-05).
 *
 * OpenVM keeps user-started Linux terminal/desktop sessions running in realtime
 * while the app is backgrounded. Doze/App-Standby throttling stalls those
 * sessions (frozen shell, dead GUI). Exempting the app — at the user's explicit,
 * optional request — is a legitimate use of `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
 * under Play policy; the prompt is only ever triggered by user action (onboarding
 * "Enable" button) and is fully skippable.
 *
 * API contract (used by OnboardingScreen):
 *  - [isIgnored]: cheap, thread-safe state check (PowerManager).
 *  - [requestExemption]: fires the system exemption dialog for this package,
 *    with graceful fallbacks if the OEM lacks the dialog.
 */
object BatteryOptimizationHelper {

    private const val TAG = "BatteryOptimization"

    /**
     * True when this package is exempt from Doze/App-Standby battery
     * optimization. Devices without Doze (pre-M) are treated as exempt.
     * Never throws.
     */
    fun isIgnored(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return try {
            val pm = context.applicationContext
                .getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        } catch (e: Exception) {
            Log.w(TAG, "isIgnoringBatteryOptimizations failed: ${e.message}")
            false
        }
    }

    /**
     * Open the system dialog asking the user to exempt OpenVM from battery
     * optimization (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` with the
     * package URI). Falls back to the global battery-optimization list, then to
     * the app details screen if the OEM hides the direct dialog. Safe to call
     * from the UI thread; never throws.
     */
    fun requestExemption(activity: Activity) {
        try {
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(intent)
            Log.i(TAG, "Requested battery-optimization exemption dialog")
            return
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "Exemption dialog not available: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Exemption dialog failed: ${e.message}")
        }

        // Fallback 1: global "battery optimization" list screen.
        try {
            activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            Log.i(TAG, "Opened global battery-optimization settings")
            return
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "Battery optimization settings not available: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Battery optimization settings failed: ${e.message}")
        }

        // Fallback 2: app details (user can still find "Battery" there).
        try {
            activity.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${activity.packageName}")
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "App details fallback failed: ${e.message}")
        }
    }
}
