package com.openvm

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner

/**
 * Wiring of [X11ServiceStarter]: from a non-activity (background) context the
 * service must be started with startForegroundService — the plain-startService
 * path (no FGS deadline) is reserved for visible GUI windows, see
 * [X11ServiceStartPolicyTest] for the decision table.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class X11ServiceStarterRobolectricTest {

    private lateinit var appContext: Context

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        SessionLifecycleGate.setAllowed(appContext, true)
    }

    @Test
    fun nonActivityContextUsesForegroundServiceStart() {
        val intent = Intent(appContext, X11Service::class.java).apply {
            putExtra("args", arrayOf(":0", "-ac", "-noreset"))
            putExtra("TMPDIR", "/data/user/0/com.openvm/cache/container_c1_tmp")
            putExtra("CALLER", "test-bg")
        }
        val mode = X11ServiceStarter.start(appContext, intent)
        assertEquals("startForegroundService", mode)
    }

    @Test
    fun startKeepsSessionGateAllowedForServiceOnCreate() {
        val intent = Intent(appContext, X11Service::class.java).apply {
            putExtra("TMPDIR", "/data/user/0/com.openvm/cache/container_c2_tmp")
        }
        X11ServiceStarter.start(appContext, intent)
        // X11Service.onCreate promotes to FGS only while the gate allows it.
        assertTrue(SessionLifecycleGate.isAllowed(appContext))
    }
}
