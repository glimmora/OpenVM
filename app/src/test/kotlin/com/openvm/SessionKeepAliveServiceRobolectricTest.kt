package com.openvm

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Foreground keep-alive service semantics (Crash D hardening):
 *  - promotes with the shared "OpenVM session active" notification + Terminate
 *    action while the lifecycle gate allows a session,
 *  - START_STICKY only while a session is allowed (survives swipe-away /
 *    process death redelivery), START_NOT_STICKY + immediate stop after the
 *    user terminates,
 *  - never uses a transient popup — the session surface is the system
 *    notification itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SessionKeepAliveServiceRobolectricTest {

    private lateinit var context: Context
    private var service: SessionKeepAliveService? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        // Reset the companion statics (isRunning / activeContainerId) and the
        // service-scoped wake lock between tests.
        try {
            service?.onDestroy()
        } catch (_: Exception) {
        }
        service = null
    }

    private fun startIntent(): Intent = Intent(context, SessionKeepAliveService::class.java).apply {
        action = SessionKeepAliveService.ACTION_START
        putExtra(SessionKeepAliveService.EXTRA_CONTAINER_ID, "c1")
        putExtra(SessionKeepAliveService.EXTRA_TITLE, SessionNotificationManager.NOTIFICATION_TITLE)
        putExtra(SessionKeepAliveService.EXTRA_TEXT, "Debian · terminal only")
        putExtra(SessionKeepAliveService.EXTRA_ICON_RES, R.drawable.ic_debian)
    }

    private fun createdService(): SessionKeepAliveService {
        val controller = Robolectric.buildService(SessionKeepAliveService::class.java)
        service = controller.create().get()
        return service!!
    }

    @Test
    fun allowedSessionPromotesWithSharedNotificationAndTerminateAction() {
        SessionLifecycleGate.setAllowed(context, true)
        val svc = createdService()
        assertTrue("service must be running after promote", SessionKeepAliveService.isRunning)

        val result = svc.onStartCommand(startIntent(), 0, 0)
        assertEquals(Service.START_STICKY, result)
        assertEquals("c1", SessionKeepAliveService.activeContainerId)

        val shadow = shadowOf(svc)
        assertEquals(SessionNotificationManager.NOTIFICATION_ID, shadow.lastForegroundNotificationId)
        val notif = shadow.lastForegroundNotification
        assertNotNull("startForeground must have been called", notif)
        assertEquals(
            SessionNotificationManager.NOTIFICATION_TITLE,
            notif!!.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        )
        assertEquals(
            "Debian · terminal only",
            notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        )
        val terminateAction = notif.actions?.firstOrNull()
        assertNotNull("session notification must carry the Terminate action", terminateAction)
        assertEquals("Terminate", terminateAction?.title?.toString())
    }

    @Test
    fun stickyRedeliveryWithNullIntentKeepsSessionAlive() {
        SessionLifecycleGate.setAllowed(context, true)
        val svc = createdService()
        svc.onStartCommand(startIntent(), 0, 0)

        // Process death + START_STICKY restart delivers a null intent.
        val result = svc.onStartCommand(null, 0, 1)
        assertEquals(Service.START_STICKY, result)
        assertTrue(SessionKeepAliveService.isRunning)
        assertEquals("c1", SessionKeepAliveService.activeContainerId)
    }

    @Test
    fun gateDeniedAfterRestartStopsServiceWithNotSticky() {
        // Fresh process, user terminated the session before the sticky restart.
        val svc = createdService()
        assertFalse("gate defaults to denied — onCreate must stop immediately", SessionKeepAliveService.isRunning)

        val result = svc.onStartCommand(startIntent(), 0, 0)
        assertEquals(Service.START_NOT_STICKY, result)
        assertFalse(SessionKeepAliveService.isRunning)
        assertNull(SessionKeepAliveService.activeContainerId)
    }

    @Test
    fun stopActionClearsForegroundStateAndDeniesGate() {
        SessionLifecycleGate.setAllowed(context, true)
        val svc = createdService()
        svc.onStartCommand(startIntent(), 0, 0)
        assertTrue(SessionKeepAliveService.isRunning)

        val result = svc.onStartCommand(
            Intent(context, SessionKeepAliveService::class.java).apply {
                action = SessionKeepAliveService.ACTION_STOP
            },
            0,
            1
        )
        assertEquals(Service.START_NOT_STICKY, result)
        assertFalse(SessionKeepAliveService.isRunning)
        assertNull(SessionKeepAliveService.activeContainerId)
        assertFalse("stop must deny the gate so sticky restarts cannot repost", SessionLifecycleGate.isAllowed(context))
    }

    @Test
    fun taskRemovedKeepsSessionAlive() {
        SessionLifecycleGate.setAllowed(context, true)
        val svc = createdService()
        svc.onStartCommand(startIntent(), 0, 0)

        // Swipe-away from Recents must NOT end the session.
        svc.onTaskRemoved(null)

        assertTrue(SessionKeepAliveService.isRunning)
        assertEquals("c1", SessionKeepAliveService.activeContainerId)
    }

    @Test
    fun minimalUrgentNotificationStillSatisfiesFgsContractWhenDenied() {
        // Even when the session is denied, the service briefly promotes before
        // stopping so a racing startForegroundService never kills the process.
        val svc = createdService()
        assertEquals(
            SessionNotificationManager.NOTIFICATION_ID,
            shadowOf(svc).lastForegroundNotificationId
        )
    }

    @Test
    fun smallIconFallsBackToAppIconForWideLogoPngs() {
        val svc = createdService()
        val appIcon = svc.applicationInfo.icon
        assertTrue("Robolectric resolves the real launcher icon", appIcon != 0)

        // Vector distro marks are safe in the status-bar slot.
        assertEquals(R.drawable.ic_debian, svc.safeSmallIcon(R.drawable.ic_debian))
        assertEquals(R.drawable.ic_kali, svc.safeSmallIcon(R.drawable.ic_kali))

        // Full-color / wide logo PNGs render broken as smallIcon on OEMs.
        assertEquals(appIcon, svc.safeSmallIcon(R.drawable.ic_alpine))
        assertEquals(appIcon, svc.safeSmallIcon(R.drawable.ic_ubuntu))
        assertEquals(appIcon, svc.safeSmallIcon(R.drawable.ic_archlinux))
        assertEquals(appIcon, svc.safeSmallIcon(0))
    }

    @Test
    fun ensureChannelIsIdempotentAndNeverThrows() {
        SessionKeepAliveService.ensureChannel(context)
        SessionKeepAliveService.ensureChannel(context)
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        assertEquals(
            "Session Status",
            nm?.getNotificationChannel(SessionKeepAliveService.CHANNEL_ID)?.name?.toString()
        )
    }
}
