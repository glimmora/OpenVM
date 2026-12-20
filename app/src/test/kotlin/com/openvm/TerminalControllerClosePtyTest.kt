package com.openvm

import android.content.Context
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.tabs.TabLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Wake-lock pairing regression: the terminal session PARTIAL wake lock is
 * acquired when the first session spawns (shared with the GUI session) and
 * must be released by the teardown-all path [TerminalController.closePty] —
 * Terminate (notification / in-app Stop) and onDestroy funnel through it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TerminalControllerClosePtyTest {

    @Test
    fun closePtyReleasesTheSessionWakeLock() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Robolectric's application context does not carry the manifest theme, so
        // Material's ThemeEnforcement would reject the TabLayout that closePty()
        // asks the delegate for — apply the app's real theme first.
        context.setTheme(R.style.Theme_OpenVM)
        var acquireCount = 0
        var releaseCount = 0

        val viewDelegate = object : TerminalViewDelegate {
            override fun getTerminalOutputView(): TextView = TextView(context)
            override fun getTerminalScrollView(): ScrollView = ScrollView(context)
            override fun getTerminalCursorView(): android.view.View = android.view.View(context)
            override fun getTabLayoutTerminal(): TabLayout = TabLayout(context)
            override fun getSessionThemes(): MutableMap<String, String> = mutableMapOf()
            override fun runOnUiThread(action: () -> Unit) {
                action()
            }
            override fun acquireWakeLock() {
                acquireCount++
            }
            override fun releaseWakeLock() {
                releaseCount++
            }
            override fun switchToHomeTab() {}
            override fun updateSessionNotification(containerId: String, ram: Int) {}
            override fun notifyTerminalOutputChanged() {}
        }

        val controller = TerminalController(
            context = context,
            containerManager = ContainerManager(context),
            bootstrap = null,
            terminalBridge = TerminalBridge(),
            terminalSessionManager = TerminalSessionManager(),
            activeContainerIdProvider = { null },
            onSessionSelected = {},
            viewDelegate = viewDelegate
        )

        controller.closePty()

        assertEquals(
            "closePty must release the session wake lock (else CPU stays awake up to 12h)",
            1,
            releaseCount
        )
        assertEquals("no acquire happens during teardown", 0, acquireCount)

        // Repeated teardown (Terminate racing onDestroy) stays balanced —
        // MainActivity.releaseWakeLock is idempotent on the real activity too.
        controller.closePty()
        assertEquals(2, releaseCount)
    }
}
