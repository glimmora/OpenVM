package com.openvm

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.core.view.WindowInsetsCompat

/** Fullscreen / cutout / keep-screen-on for Wayland surface. */

internal fun WaylandActivity.setupFullscreen() {
    val fullscreen = sharedPrefs.getBoolean("fullscreen", true)
    val keepScreenOn = sharedPrefs.getBoolean("keepScreenOn", true)
    val hideCutout = sharedPrefs.getBoolean("hideCutout", false)

    // Edge-to-edge for all users (API 35+). NativeActivity cannot use
    // ComponentActivity.enableEdgeToEdge(); mirror that behavior with WindowCompat.
    androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
    }

    if (keepScreenOn) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    } else {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    val controller = androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
    val systemBars =
        androidx.core.view.WindowInsetsCompat.Type.statusBars() or
            androidx.core.view.WindowInsetsCompat.Type.navigationBars()
    if (fullscreen) {
        controller.hide(systemBars)
        controller.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    } else {
        controller.show(systemBars)
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val attrs = window.attributes
        // Avoid deprecated SHORT_EDGES / DEFAULT. NEVER = avoid notch; ALWAYS = into cutout.
        attrs.layoutInDisplayCutoutMode = when {
            hideCutout -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else -> attrs.layoutInDisplayCutoutMode
        }
        window.attributes = attrs
    }
}
