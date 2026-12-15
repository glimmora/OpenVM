package com.openvm

import android.app.Activity
import android.content.Context
import android.util.Log
import android.view.WindowManager
import androidx.preference.PreferenceManager

/** Screen active & Wake lock management */

/**
 * Hard cap for the terminal PARTIAL_WAKE_LOCK. A lost release path must never hold
 * the CPU awake forever (battery drain + Play Protect battery-heuristic flags).
 * 12h covers the longest realistic session; active sessions re-acquire on refresh,
 * so an expired lock is transparently replaced by the next acquire call.
 */
private const val TERMINAL_WAKELOCK_TIMEOUT_MS = 12L * 60 * 60 * 1000

/**
 * Applies or clears [WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON] on the activity window
 * based on the "keepScreenOn" shared preference (default true).
 */
internal fun Activity.applyKeepScreenOnPreference() {
    val sharedPrefs = PreferenceManager.getDefaultSharedPreferences(this)
    val keepScreenOn = sharedPrefs.getBoolean("keepScreenOn", true)
    runOnUiThread {
        try {
            if (keepScreenOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        } catch (e: Exception) {
            Log.w("ScreenKeepOn", "Failed to update FLAG_KEEP_SCREEN_ON: ${e.message}")
        }
    }
}

internal fun MainActivity.acquireWakeLock() {
    // Already held — nothing to do (also covers repeat calls from both delegates).
    val current = wakeLock
    if (current != null && current.isHeld) return

    // Drop a stale/expired reference so a timed-out lock is replaced, not reused.
    if (current != null) {
        try {
            if (current.isHeld) current.release()
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    try {
        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "OpenVM:TerminalWakeLock")
        // Bounded acquire: 12h safety net so a missed release cannot drain the
        // battery indefinitely (SessionKeepAliveService holds its own lock for
        // background survival; this one is Activity/session-scoped).
        wakeLock?.acquire(TERMINAL_WAKELOCK_TIMEOUT_MS)
        Log.d("WakeLock", "WakeLock acquired (${TERMINAL_WAKELOCK_TIMEOUT_MS / 3600000}h timeout)")
    } catch (e: Exception) {
        Log.e("WakeLock", "WakeLock acquire failed", e)
        wakeLock = null
    }
}

internal fun MainActivity.releaseWakeLock() {
    if (wakeLock != null) {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (e: Exception) {
            Log.e("WakeLock", "Error releasing wake lock", e)
        }
        wakeLock = null
        Log.d("WakeLock", "WakeLock released")
    }
}
