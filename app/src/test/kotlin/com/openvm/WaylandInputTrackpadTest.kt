package com.openvm

import android.view.KeyEvent
import android.view.MotionEvent
import androidx.preference.PreferenceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Input translation for the Wayland activity: trackpad → mouse mapping
 * (bounds math, speed factor, tap vs drag click synthesis), sticky modifier
 * meta state, and char → keycode/scan-code mapping.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class WaylandInputTrackpadTest {

    /** Records the events that reach the window (what the compositor would see). */
    class RecordingWaylandActivity : WaylandActivity() {
        val deliveredTouches = mutableListOf<MotionEvent>()
        val recordedKeyDowns = mutableListOf<Pair<Int, Int>>()

        override fun onTouchEvent(event: MotionEvent): Boolean {
            deliveredTouches.add(MotionEvent.obtain(event))
            return super.onTouchEvent(event)
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
            recordedKeyDowns.add(keyCode to (event?.metaState ?: 0))
            return super.onKeyDown(keyCode, event)
        }
    }

    private fun activity(): RecordingWaylandActivity {
        val a = Robolectric.buildActivity(RecordingWaylandActivity::class.java).get()
        // WaylandActivity.dispatch*Event always falls through to the Activity
        // super, which dispatches into the window DecorView — Robolectric only
        // installs one via setContentView, and the real onCreate cannot run here
        // (NativeActivity loads libwayland_compositor.so, unavailable on the JVM).
        a.setContentView(android.view.View(a))
        return a
    }

    private fun touch(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long): MotionEvent =
        MotionEvent.obtain(downTime, eventTime, action, x, y, 0)

    private fun synthesizedClicks(a: RecordingWaylandActivity): List<MotionEvent> =
        a.deliveredTouches.filter { it.action == MotionEvent.ACTION_DOWN && (it.buttonState and MotionEvent.BUTTON_PRIMARY) != 0 }

    // ── Trackpad mapping ────────────────────────────────────────────────────

    @Test
    fun firstTouchCentersPointerAndRecordsGestureStart() {
        val a = activity()
        val m = a.resources.displayMetrics
        assertEquals(0f, a.mouseX, 0.001f)
        assertEquals(0f, a.mouseY, 0.001f)

        a.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 10f, 20f, 1000L, 1000L))

        assertEquals(m.widthPixels / 2f, a.mouseX, 0.001f)
        assertEquals(m.heightPixels / 2f, a.mouseY, 0.001f)
        assertEquals(10f, a.trackpadDownX, 0.001f)
        assertEquals(20f, a.trackpadDownY, 0.001f)
        assertEquals(10f, a.lastTouchX, 0.001f)
        assertEquals(20f, a.lastTouchY, 0.001f)
        // Raw touch never reaches the compositor in trackpad mode: it is
        // converted to a hover event with a mouse source.
        val delivered = a.deliveredTouches.single()
        assertEquals(MotionEvent.ACTION_HOVER_ENTER, delivered.action)
        assertEquals(android.view.InputDevice.SOURCE_MOUSE, delivered.source)
    }

    @Test
    fun movesAccumulateDeltasAndClampToScreenBounds() {
        val a = activity()
        val m = a.resources.displayMetrics
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 10f, 20f, 1000L, 1000L))

        a.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 40f, 20f, 1000L, 1040L))
        assertEquals(m.widthPixels / 2f + 30f, a.mouseX, 0.001f)
        assertEquals(m.heightPixels / 2f, a.mouseY, 0.001f)

        // Huge jump far past the left edge clamps at 0.
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, -5000f, 20f, 1000L, 1060L))
        assertEquals(0f, a.mouseX, 0.001f)

        // Huge jump far past the right edge clamps at the screen width.
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 20000f, 20f, 1000L, 1080L))
        assertEquals(m.widthPixels.toFloat(), a.mouseX, 0.001f)

        // Vertical clamp works the same way.
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 20000f, -9000f, 1000L, 1100L))
        assertEquals(0f, a.mouseY, 0.001f)
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 20000f, 40000f, 1000L, 1120L))
        assertEquals(m.heightPixels.toFloat(), a.mouseY, 0.001f)
    }

    @Test
    fun pointerSpeedFactorScalesDeltas() {
        val a = activity()
        val m = a.resources.displayMetrics
        PreferenceManager.getDefaultSharedPreferences(a)
            .edit().putInt("capturedPointerSpeedFactor", 200).commit()
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 100f, 100f, 1000L, 1000L))
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 110f, 100f, 1000L, 1050L))
        // 10px finger delta at 2.0x speed moves the pointer 20px.
        assertEquals(m.widthPixels / 2f + 20f, a.mouseX, 0.001f)
    }

    @Test
    fun tapSynthesizesLeftClick() {
        val a = activity()
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 50f, 60f, 1000L, 1000L))
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_UP, 50f, 60f, 1000L, 1080L))

        val clicks = synthesizedClicks(a)
        assertEquals("tap must synthesize exactly one click", 1, clicks.size)
        val click = clicks.single()
        assertEquals(MotionEvent.BUTTON_PRIMARY, click.buttonState and MotionEvent.BUTTON_PRIMARY)
        assertEquals(android.view.InputDevice.SOURCE_MOUSE, click.source)
        // The synthesized release follows the press.
        val clickIndex = a.deliveredTouches.indexOf(click)
        assertEquals(MotionEvent.ACTION_UP, a.deliveredTouches[clickIndex + 1].action)
        // The gesture ends with the pointer leaving the surface.
        assertEquals(MotionEvent.ACTION_HOVER_EXIT, a.deliveredTouches.last().action)
    }

    @Test
    fun quickDragDoesNotSynthesizeClick() {
        val a = activity()
        // Fast gesture (< 300ms) with 60px total movement — historically the
        // drag distance was measured from the last move sample, so the release
        // looked like a tap and clicked.
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 50f, 60f, 1000L, 1000L))
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 80f, 60f, 1000L, 1040L))
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 110f, 60f, 1000L, 1090L))
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_UP, 110f, 60f, 1000L, 1100L))
        assertEquals("quick drag must not click", 0, synthesizedClicks(a).size)
    }

    @Test
    fun slowSmallMovementDoesNotSynthesizeClick() {
        val a = activity()
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 50f, 60f, 1000L, 1000L))
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_UP, 55f, 62f, 1000L, 1500L))
        assertEquals("slow gesture must not click", 0, synthesizedClicks(a).size)
    }

    @Test
    fun tapPredicateUsesTotalGestureDistance() {
        // Pure predicate behind the tap decision.
        assertTrue(isTrackpadTap(10f, 10f, 25f, 15f, durationMs = 200))
        assertFalse(isTrackpadTap(10f, 10f, 45f, 10f, durationMs = 200)) // 35px drag
        assertFalse(isTrackpadTap(10f, 10f, 15f, 12f, durationMs = 400)) // too slow
    }

    @Test
    fun absoluteTouchModePassesOriginalEventThrough() {
        val a = activity()
        PreferenceManager.getDefaultSharedPreferences(a)
            .edit().putString("touchMode", "0").commit()
        a.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 10f, 20f, 1000L, 1000L))
        val delivered = a.deliveredTouches.single()
        // Un-converted: original action, coordinates, and non-mouse source.
        assertEquals(MotionEvent.ACTION_DOWN, delivered.action)
        assertEquals(10f, delivered.x, 0.001f)
        assertEquals(20f, delivered.y, 0.001f)
        assertFalse("raw touch must keep its source", delivered.source == android.view.InputDevice.SOURCE_MOUSE)
    }

    // ── Sticky modifiers / meta state ──────────────────────────────────────

    @Test
    fun metaStateTracksStickyModifiers() {
        val a = activity()
        assertEquals(0, a.getMetaState())

        a.onSpecialKeyPressed("CTRL")
        assertEquals(KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON, a.getMetaState())

        a.onSpecialKeyPressed("ALT")
        a.onSpecialKeyPressed("SHIFT")
        a.onSpecialKeyPressed("FN")
        assertEquals(
            KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or
                KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON or
                KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON or
                KeyEvent.META_FUNCTION_ON,
            a.getMetaState()
        )

        // Toggling twice clears the state again.
        a.onSpecialKeyPressed("CTRL")
        a.onSpecialKeyPressed("ALT")
        a.onSpecialKeyPressed("SHIFT")
        a.onSpecialKeyPressed("FN")
        assertEquals(0, a.getMetaState())
    }

    @Test
    fun stickyModifiersMergeIntoDispatchedKeyEvents() {
        val a = activity()
        a.onSpecialKeyPressed("CTRL")
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
        val recorded = a.recordedKeyDowns.singleOrNull { it.first == KeyEvent.KEYCODE_A }
        assertNotNull("key must reach the window", recorded)
        assertEquals(
            KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON,
            recorded!!.second and (KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        )
    }

    @Test
    fun clipboardShortcutsTemporarilyForceCtrlAndRestoreIt() {
        val a = activity()
        for (key in listOf("COPY", "PASTE", "SAVE")) {
            assertFalse(a.isCtrlActive)
            a.onSpecialKeyPressed(key)
            // Ctrl is pressed only for the injected stroke, never left sticky.
            assertFalse("$key must restore ctrl state", a.isCtrlActive)
        }
    }

    @Test
    fun specialKeysDriveStrokesWithoutCrashing() {
        val a = activity()
        for (key in listOf(
            "LEFT", "UP", "DOWN", "RIGHT", "ENTER", "ESC", "TAB",
            "HOME", "END", "PGUP", "PGDN", "INS", "DEL"
        )) {
            a.onSpecialKeyPressed(key)
        }
        // Arrows etc. must not toggle modifier state.
        assertEquals(0, a.getMetaState())
    }

    // ── Char → keycode/scan-code mapping ───────────────────────────────────

    @Test
    fun lettersMapToLinuxScanCodes() {
        val a = activity()
        val expected = mapOf(
            'q' to 16, 'w' to 17, 'e' to 18, 'r' to 19, 't' to 20, 'y' to 21,
            'u' to 22, 'i' to 23, 'o' to 24, 'p' to 25,
            'a' to 30, 's' to 31, 'd' to 32, 'f' to 33, 'g' to 34, 'h' to 35,
            'j' to 36, 'k' to 37, 'l' to 38,
            'z' to 44, 'x' to 45, 'c' to 46, 'v' to 47, 'b' to 48, 'n' to 49, 'm' to 50
        )
        for ((c, scan) in expected) {
            val mapping = a.getKeyCodeAndScanCode(c)
            assertNotNull("missing mapping for '$c'", mapping)
            assertEquals("scan code for '$c'", scan, mapping!!.second)
            assertFalse("lowercase must not press shift", mapping.third)
        }
    }

    @Test
    fun digitsAndShiftedSymbolsRequireShift() {
        val a = activity()
        val digits = mapOf(
            '1' to KeyEvent.KEYCODE_1, '2' to KeyEvent.KEYCODE_2, '3' to KeyEvent.KEYCODE_3,
            '4' to KeyEvent.KEYCODE_4, '5' to KeyEvent.KEYCODE_5, '6' to KeyEvent.KEYCODE_6,
            '7' to KeyEvent.KEYCODE_7, '8' to KeyEvent.KEYCODE_8, '9' to KeyEvent.KEYCODE_9,
            '0' to KeyEvent.KEYCODE_0
        )
        for ((c, keyCode) in digits) {
            assertEquals(keyCode, a.getKeyCodeAndScanCode(c)!!.first)
            assertFalse(a.getKeyCodeAndScanCode(c)!!.third)
        }
        for (c in "!@#\$%^&*()_+{}|:\"<>?~".toCharArray()) {
            assertEquals("'$c' needs shift", true, a.getKeyCodeAndScanCode(c)!!.third)
        }
        // Uppercase letters also imply shift.
        assertTrue(a.getKeyCodeAndScanCode('A')!!.third)
        assertEquals(KeyEvent.KEYCODE_A, a.getKeyCodeAndScanCode('A')!!.first)
    }

    @Test
    fun unmappableCharsReturnNull() {
        val a = activity()
        for (c in listOf('é', 'É', '€', '½', 'ß')) {
            assertNull("'$c' should be unmapped", a.getKeyCodeAndScanCode(c))
        }
    }

    @Test
    fun unmappableCharsFallBackToKeyCharacterMap() {
        val a = activity()
        // Must not throw even though the char has no direct mapping.
        a.dispatchCharEvents('ß')
        a.dispatchCharEvents('\n')
        a.dispatchCharEvents(' ')
    }
}
