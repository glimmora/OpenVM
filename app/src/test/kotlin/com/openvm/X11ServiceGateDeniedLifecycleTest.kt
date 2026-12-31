package com.openvm

import android.app.Service
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Gate-denied lifecycle of [X11Service]: a session that is not allowed must
 * promote to foreground (FGS contract) and then stop itself without ever
 * spawning the native X server thread. Uses only gate-denied / legacy-guard
 * paths so no `:x11` native thread is created inside the JVM test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class X11ServiceGateDeniedLifecycleTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        SessionLifecycleGate.setAllowed(context, false)
        SessionLifecycleGate.setUserStopInProgress(context, false)
    }

    @Test
    fun onCreateWithDeniedGateStopsServiceWithoutNativeStart() {
        val controller = Robolectric.buildService(X11Service::class.java)
        val service = controller.get()
        controller.create() // gate denied → promoteToForeground + stopAfterPromoted

        // A second start command after the denied onCreate still refuses and
        // does not resurrect the session.
        val mode = service.onStartCommand(Intent(context, X11Service::class.java), 0, 1)
        assertEquals(Service.START_NOT_STICKY, mode)
        controller.destroy()
    }

    @Test
    fun onStartCommandWithDeniedGateReturnsNotSticky() {
        val controller = Robolectric.buildService(X11Service::class.java).create()
        val service = controller.get()
        val intent = Intent(context, X11Service::class.java).apply {
            putExtra("args", arrayOf(":0", "-ac", "-noreset"))
            putExtra("TMPDIR", "/data/user/0/com.openvm/cache/container_c1_tmp")
            putExtra("CALLER", "test")
        }
        val mode = service.onStartCommand(intent, 0, 1)
        assertEquals(Service.START_NOT_STICKY, mode)
        controller.destroy()
    }

    @Test
    fun allowedSessionStillRefusesLegacyTermuxTmpPath() {
        // Gate allowed, but the legacy files/usr/tmp path sabotaged the socket
        // bridge historically — onStartCommand must reject it before starting
        // the native server and must not report a sticky/re-delivered restart.
        SessionLifecycleGate.setAllowed(context, true)
        try {
            val controller = Robolectric.buildService(X11Service::class.java).create()
            val service = controller.get()
            val intent = Intent(context, X11Service::class.java).apply {
                putExtra("args", arrayOf(":0", "-ac", "-noreset"))
                putExtra("TMPDIR", "/data/data/com.openvm/files/usr/tmp")
                putExtra("CALLER", "test")
            }
            val mode = service.onStartCommand(intent, 0, 1)
            assertEquals(Service.START_NOT_STICKY, mode)
            controller.destroy()
        } finally {
            SessionLifecycleGate.setAllowed(context, false)
        }
    }

    @Test
    fun stopClearsTheSessionGateForAllCallers() {
        // Notification Terminate path: X11Service.stop() must deny the gate so a
        // redelivered/sticky restart cannot repost the session notification.
        SessionLifecycleGate.setAllowed(context, true)
        X11Service.stop(context)
        assertFalse(SessionLifecycleGate.isAllowed(context))
    }
}
