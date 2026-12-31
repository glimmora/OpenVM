package com.openvm

import android.content.Context
import android.os.Looper
import android.view.KeyEvent
import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/**
 * Wayland activity lifecycle pieces that are testable on the JVM:
 * overlay timer teardown, fullscreen window flags, boot label resolution,
 * and the dispatchKeyEvent state machine (volume / back / double-ESC).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class WaylandLifecycleTeardownTest {

    private fun activity(): WaylandActivity {
        val a = Robolectric.buildActivity(WaylandActivity::class.java).get()
        // dispatchKeyEvent falls through to the Activity super, which dispatches
        // into the window DecorView — Robolectric only installs one via
        // setContentView, and the real onCreate cannot run here (NativeActivity
        // loads libwayland_compositor.so, unavailable on the JVM).
        a.setContentView(android.view.View(a))
        return a
    }

    // ── Overlay timer teardown ──────────────────────────────────────────────

    @Test
    fun cancelOverlayTimersStopsAutoHideFromFiring() {
        val a = activity()
        a.menuExpanded = false
        a.isImeVisible = false
        a.isDraggingPill = false
        a.isPillHidden = false

        a.pillAutoHideHandler.postDelayed(a.pillAutoHideRunnable, 5000)
        a.cancelOverlayTimers()

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertFalse("auto-hide must not run after cancelOverlayTimers", a.isPillHidden)
    }

    @Test
    fun autoHideTimerReallyFiresWithoutCancel() {
        // Control for the test above: proves the timer is live and observable.
        val a = activity()
        a.menuExpanded = false
        a.isImeVisible = false
        a.isDraggingPill = false
        a.isPillHidden = false
        a.pillAutoHideHandler.postDelayed(a.pillAutoHideRunnable, 5000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertTrue(a.isPillHidden)
    }

    @Test
    fun watchdogNeverRunsAfterCancelAndTerminates() {
        val a = activity()
        a.isPillPopupInitialized = true
        a.pillWatchdogHandler.postDelayed(a.pillWatchdogRunnable, 3000)
        a.cancelOverlayTimers()
        // A cancelled watchdog must not fire within its window; the scheduler
        // must drain (a self-reposting runnable would keep re-arming).
        a.isPillHidden = false
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertFalse(a.isPillHidden)
    }

    // ── Fullscreen / window flags ───────────────────────────────────────────

    private fun preparedActivity(): WaylandActivity {
        val a = activity()
        a.sharedPrefs = a.getSharedPreferences(a.packageName + "_preferences", Context.MODE_PRIVATE)
        a.sharedPrefs.edit().clear().commit()
        return a
    }

    @Test
    fun defaultSettingsKeepScreenOnAndFullscreen() {
        val a = preparedActivity()
        a.setupFullscreen()
        val flags = a.window.attributes.flags
        assertTrue(
            "FLAG_KEEP_SCREEN_ON must be set by default",
            flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        )
        // Default hideCutout=false on API 28 keeps the mode away from NEVER.
        assertTrue(
            a.window.attributes.layoutInDisplayCutoutMode !=
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
        )
    }

    @Test
    fun keepScreenOffClearsWindowFlag() {
        val a = preparedActivity()
        a.sharedPrefs.edit().putBoolean("keepScreenOn", false).commit()
        a.setupFullscreen()
        assertEquals(
            0,
            a.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
    }

    @Test
    fun hideCutoutPrefMapsToCutoutModeNever() {
        val a = preparedActivity()
        a.sharedPrefs.edit().putBoolean("hideCutout", true).commit()
        a.setupFullscreen()
        assertEquals(
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER,
            a.window.attributes.layoutInDisplayCutoutMode
        )
    }

    // ── Boot label resolution (loading overlay) ─────────────────────────────

    @Test
    fun bootLabelDefaultsToBootingDesktop() {
        val a = activity()
        assertTrue(a.showLoadingOverlay)
        assertEquals("Booting Desktop", a.bootingLabel)
        assertEquals("Booting Desktop", a.resolveBootingLabel())
    }

    @Test
    fun bootLabelIntentExtraWinsAndIsTrimmed() {
        val a = activity()
        a.intent.putExtra("OPENVM_BOOT_LABEL", "  Booting Kali  ")
        assertEquals("Booting Kali", a.resolveBootingLabel())
        // Blank extras fall through to the default.
        a.intent.putExtra("OPENVM_BOOT_LABEL", "   ")
        assertEquals("Booting Desktop", a.resolveBootingLabel())
    }

    @Test
    fun bootLabelFallsBackToActiveContainerName() {
        val a = activity()
        val mgr = ContainerManager(a)
        val created = mgr.createNewContainer(
            distro = "debian",
            de = "xfce4",
            wm = "none",
            software = emptyList(),
            guiMode = "wayland"
        )
        assertTrue(mgr.addContainer(created))
        mgr.updateContainer(mgr.getContainer(created.id)!!.copy(name = "Kali Lab"))
        a.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
            .edit().putString("active_container_id", created.id).commit()
        assertEquals("Booting Kali Lab", a.resolveBootingLabel())
    }

    // ── Key dispatch state machine ──────────────────────────────────────────

    @Test
    fun volumeKeysPassThroughUnconsumed() {
        val a = activity()
        for (code in listOf(
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE
        )) {
            assertFalse(
                "volume key must pass through",
                a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            )
        }
    }

    @Test
    fun backKeyIsConsumedByStateMachine() {
        val a = activity()
        assertTrue(a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        // ACTION_UP routes into onBackPressed (which intentionally ignores it).
        assertTrue(a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        assertFalse(a.isFinishing)
    }

    @Test
    fun singleEscapeArmsDoubleExitWithHint() {
        val a = activity()
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE))
        assertTrue(a.doubleEscPressedOnce)
        // The one-shot first-Esc hint is an AlertDialog (UI policy: no toasts).
        assertNotNull("first Esc must show the hint dialog", ShadowDialog.getLatestDialog())
    }
}
