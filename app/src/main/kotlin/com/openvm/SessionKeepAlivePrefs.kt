package com.openvm

import android.content.Context

/**
 * User preference for background session keep-alive ("realtime" sessions).
 *
 * When ON (the default) terminal PTYs survive the user swiping the app away from
 * Recents — [MainActivity.onDestroy] skips the PTY teardown while a session is
 * live and [SessionKeepAliveService] keeps the process alive in the foreground.
 *
 * When OFF the legacy behavior applies: swiping the app away SIGKILLs all shells.
 *
 * Stored in the shared `openvm_settings` preferences so it sits next to the other
 * user-facing settings. Read/written from the main process only, so [apply] is fine
 * (unlike [SessionLifecycleGate], which needs cross-process commit semantics).
 */
object SessionKeepAlivePrefs {
    private const val PREFS = "openvm_settings"

    /** SharedPreferences key — default is enabled. */
    const val KEY_KEEP_ALIVE = "session_keep_alive"

    fun isKeepAliveEnabled(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_KEEP_ALIVE, true)
    }

    fun setKeepAliveEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_KEEP_ALIVE, enabled)
            .apply()
    }
}
