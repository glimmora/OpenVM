package com.openvm.ops

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * UI-side entry point for the operation foreground service.
 *
 * [com.openvm.OpenVMApp.onCreate] creates the channels early via [ensureChannel]
 * (before anything can call startForegroundService); UI code calls [ensureStarted]
 * while the app is foregrounded — typically right after enqueuing or retrying an
 * operation. Both functions are idempotent.
 */
object OperationServiceController {

    private const val TAG = "OpsServiceController"

    /**
     * Latched by [ensureStarted] and cleared when the service reports its own
     * destruction ([onServiceStopped]) — an idle self-stop must never block a
     * later enqueue from restarting the service.
     */
    @Volatile
    private var started = false

    /** Create the operation notification channels. Idempotent; call from Application.onCreate. */
    fun ensureChannel(context: Context) {
        OperationForegroundService.ensureChannel(context)
    }

    /**
     * Start the operation foreground service. Safe to call repeatedly; call from
     * the UI while the app is foreground (e.g. right after enqueue/retry).
     *
     * Background-start restrictions can throw IllegalStateException on some OEMs —
     * the exception is swallowed (the app-open heal path starts the service later
     * instead) and the latch is released so the next call retries.
     */
    fun ensureStarted(context: Context) {
        if (started) return
        started = true
        // Channel must exist before startForegroundService on strict OEMs.
        OperationForegroundService.ensureChannel(context)
        try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, OperationForegroundService::class.java)
            )
        } catch (e: Exception) {
            started = false
            Log.w(TAG, "ensureStarted failed (will heal on next app open): ${e.message}")
        }
    }

    /**
     * Called by [OperationForegroundService] when it stops itself after going
     * idle (or is destroyed), so the next enqueue/retry can start it again.
     */
    internal fun onServiceStopped() {
        started = false
    }
}
