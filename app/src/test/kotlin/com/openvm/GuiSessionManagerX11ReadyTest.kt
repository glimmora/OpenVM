package com.openvm

import android.app.Activity
import com.openvm.x11.LorieView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Readiness gate and lock-file prep of the X11 session start sequence:
 * PRoot guests can only use the filesystem socket TMPDIR/.X11-unix/X0, so
 * [GuiSessionManager.waitForX11Ready] must gate on it (not binder state) and
 * stale sockets/locks from a previous session must be cleared before the
 * server binds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class GuiSessionManagerX11ReadyTest {

    private class NoopGuiViewDelegate : GuiViewDelegate {
        override fun setGuiLayoutVisible(visible: Boolean) = Unit
        override fun showLoadingStatus(status: String) = Unit
        override fun hideLoadingOverlay() = Unit
        override fun isGuiVisible(): Boolean = false
        override fun getLorieView(): LorieView =
            throw UnsupportedOperationException("not needed for X11-ready tests")
        override fun onSessionStarted() = Unit
        override fun onSessionTerminated() = Unit
        override fun startX11AudioBridge() = Unit
        override fun acquireWakeLock() = Unit
        override fun releaseWakeLock() = Unit
        override fun startStatsPoller() = Unit
        override fun stopStatsPoller() = Unit
    }

    private lateinit var activity: Activity
    private val logs = mutableListOf<String>()

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    private fun newManager(): GuiSessionManager = GuiSessionManager(
        activity = activity,
        containerManager = ContainerManager(activity),
        bootstrap = Bootstrap(activity),
        activeContainerIdProvider = { null },
        updateSessionNotificationCall = { _, _ -> },
        isProcessRunningCall = { false },
        onLog = { logs.add(it) },
        viewDelegate = NoopGuiViewDelegate()
    )

    @Test
    fun waitForX11ReadyAcceptsFilesystemSocket() {
        val manager = newManager()
        val tmp = File(activity.cacheDir, "container_ready1_tmp").apply { mkdirs() }
        File(tmp, ".X11-unix").apply { mkdirs() }
        File(tmp, ".X11-unix/X0").writeText("")

        assertTrue(manager.waitForX11Ready(tmp, timeoutMs = 500L))
        assertTrue(logs.any { it.contains("✓ X11 filesystem socket ready") })
        tmp.deleteRecursively()
    }

    @Test
    fun waitForX11ReadyAcceptsAnyXnSocket() {
        val manager = newManager()
        val tmp = File(activity.cacheDir, "container_ready2_tmp").apply { mkdirs() }
        File(tmp, ".X11-unix").apply { mkdirs() }
        // Server bound a different display number — still a usable socket.
        File(tmp, ".X11-unix/X1").writeText("")

        assertTrue(manager.waitForX11Ready(tmp, timeoutMs = 500L))
        assertTrue(logs.any { it.contains("X11 socket present under") })
        tmp.deleteRecursively()
    }

    @Test
    fun waitForX11ReadyTimesOutWithoutSocket() {
        val manager = newManager()
        val tmp = File(activity.cacheDir, "container_ready3_tmp").apply { mkdirs() }
        File(tmp, ".X11-unix").apply { mkdirs() }

        val startedAt = System.currentTimeMillis()
        val ready = manager.waitForX11Ready(tmp, timeoutMs = 300L)
        val waited = System.currentTimeMillis() - startedAt

        assertFalse(ready)
        // Must respect the deadline (100ms poll interval) instead of hanging.
        assertTrue("waited ${waited}ms for a 300ms budget", waited < 3_000L)
        assertTrue(logs.any { it.contains("X11 filesystem socket missing after 300ms") })
        tmp.deleteRecursively()
    }

    @Test
    fun prepareX11LockFilesClearsStaleSocketAndLock() {
        val manager = newManager()
        val tmp = File(activity.cacheDir, "container_lock1_tmp").apply { mkdirs() }
        val unix = File(tmp, ".X11-unix").apply { mkdirs() }
        val staleSocket = File(unix, "X0").apply { writeText("") }
        val staleLock = File(tmp, ".X0-lock").apply { writeText("12345\n") }

        manager.prepareX11LockFiles(tmp)

        assertFalse("stale X0 socket must be removed so the server can bind", staleSocket.exists())
        assertFalse("stale X0 lock must be removed or the server refuses display :0", staleLock.exists())
        assertTrue(unix.isDirectory)
        tmp.deleteRecursively()
    }

    @Test
    fun createHostTmpDirIsPerContainerAndPrepared() {
        val manager = newManager()
        val forContainer = manager.createHostTmpDir("c1")
        val legacy = manager.createHostTmpDir(null)

        assertEquals(
            File(activity.cacheDir, "container_c1_tmp").absolutePath,
            forContainer.absolutePath
        )
        assertEquals(
            File(activity.cacheDir, "container_legacy_tmp").absolutePath,
            legacy.absolutePath
        )
        assertTrue(File(forContainer, ".X11-unix").isDirectory)
        assertFalse(File(forContainer, ".X11-unix/X0").exists())
        assertFalse(File(forContainer, ".X0-lock").exists())
        activity.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }
}
