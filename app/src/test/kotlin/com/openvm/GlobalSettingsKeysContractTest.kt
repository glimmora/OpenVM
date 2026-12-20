package com.openvm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.openvm.x11.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Contract test: every preference key the app-side GlobalSettingsSheet
 * (Settings → Output / Keyboard / Pointer / Other) reads and writes must be a
 * real key understood by the X11 display module ([Prefs]), so the two modules
 * never drift apart on key naming. Defaults are compared too: a fresh install
 * must show the same switch states in the sheet as the X server assumes.
 *
 * KNOWN CROSS-MODULE DEFAULT MISMATCH (pinned below):
 * - "Reseed": app module (sheet + 6 call sites) defaults to false,
 *   display module (Prefs.java + preferences.xml) defaults to true.
 * - "PIP": app module defaults to true, display module defaults to false.
 * Until the display module's defaults are aligned with the app module, any
 * GlobalSettingsSheet "save" silently re-persists the app-side values.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class GlobalSettingsKeysContractTest {

    private lateinit var context: Context
    private lateinit var prefs: Prefs

    /**
     * Every key GlobalSettingsSheet writes to the shared preferences store in
     * saveAndBroadcast() that the display module also owns. Excluded on purpose:
     * - "togglehidden" is an app-only pref (NewContainerSheet hidden-distro
     *   toggle); the display module never registers or reads it.
     */
    private val sheetKeys = listOf(
        "displayResolutionMode", "displayFilteringMode", "touchMode",
        "transformCapturedPointer", "displayScale", "capturedPointerSpeedFactor",
        "fullscreen", "keepScreenOn", "Reseed", "PIP", "hideCutout",
        "showAdditionalKbd", "additionalKbdVisible", "showIMEWhileExternalConnected",
        "preferScancodes", "hardwareKbdScancodesWorkaround", "dexMetaKeyCapture",
        "pauseKeyInterceptingWithEsc", "filterOutWinkey", "enforceCharBasedInput",
        "scaleTouchpad", "showStylusClickOverride", "stylusIsMouse",
        "stylusButtonContactModifierMode", "showMouseHelper", "pointerCapture",
        "tapToMove", "clipboardEnable", "storeSecondaryDisplayPreferencesSeparately"
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = Prefs(context)
    }

    @Test
    fun everySheetKeyExistsInDisplayPrefsRegistry() {
        sheetKeys.forEach { key ->
            assertTrue(
                "GlobalSettingsSheet writes \"$key\" but the display module has no such pref",
                prefs.keys.containsKey(key)
            )
        }
    }

    @Test
    fun togglehiddenIsAnAppOnlyPrefNotRegisteredByDisplayModule() {
        // Documented boundary: the sheet persists it for NewContainerSheet, the
        // display module must not register it (pinned so a future display-side
        // addition is a conscious change).
        assertFalse(prefs.keys.containsKey("togglehidden"))
    }

    @Test
    fun displayDefaultsMatchSheetInitializationForAllAlignedKeys() {
        // Defaults the GlobalSettingsSheet initializes its controls with
        // (mirrors the sharedPrefs.get*(...) calls in the sheet). additionalKbdVisible
        // is written (forced true when the extra keyboard is on) but never read by
        // the sheet itself; its display-side default is pinned here too.
        assertEquals("native", prefs.displayResolutionMode.get())
        assertEquals("nearest", prefs.displayFilteringMode.get())
        assertEquals("1", prefs.touchMode.get())
        assertEquals("no", prefs.transformCapturedPointer.get())
        assertEquals(100, prefs.displayScale.get())
        assertEquals(100, prefs.capturedPointerSpeedFactor.get())
        assertEquals(true, prefs.fullscreen.get())
        assertEquals(true, prefs.keepScreenOn.get())
        assertEquals(false, prefs.hideCutout.get())
        assertEquals(true, prefs.showAdditionalKbd.get())
        assertEquals(true, prefs.additionalKbdVisible.get())
        assertEquals(true, prefs.showIMEWhileExternalConnected.get())
        assertEquals(false, prefs.preferScancodes.get())
        assertEquals(true, prefs.hardwareKbdScancodesWorkaround.get())
        assertEquals(false, prefs.dexMetaKeyCapture.get())
        assertEquals(false, prefs.pauseKeyInterceptingWithEsc.get())
        assertEquals(false, prefs.filterOutWinkey.get())
        assertEquals(false, prefs.enforceCharBasedInput.get())
        assertEquals(true, prefs.scaleTouchpad.get())
        assertEquals(false, prefs.showStylusClickOverride.get())
        assertEquals(false, prefs.stylusIsMouse.get())
        assertEquals(false, prefs.stylusButtonContactModifierMode.get())
        assertEquals(false, prefs.showMouseHelper.get())
        assertEquals(false, prefs.pointerCapture.get())
        assertEquals(false, prefs.tapToMove.get())
        assertEquals(true, prefs.clipboardEnable.get())
        assertEquals(false, prefs.storeSecondaryDisplayPreferencesSeparately.get())
    }

    @Test
    fun documentedCrossModuleDefaultMismatchesReseedAndPip() {
        // The app module (GlobalSettingsSheet, MainActivityPip, WaylandActivity,
        // MainActivityKeyboard, GuiDisplayMode, MainScreen…) reads these two keys
        // with DIFFERENT defaults than the display module. Pin the display-side
        // values so any change that aligns the modules consciously updates this.
        assertEquals(true, prefs.Reseed.get())  // app side reads default false
        assertEquals(false, prefs.PIP.get())    // app side reads default true
    }
}
