package com.openvm

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * "Terminate Session" wiring of [SessionTerminateReceiver]:
 *  - matches only [SessionNotificationManager.ACTION_TERMINATE_SESSION],
 *  - synchronously denies the lifecycle gate, marks the intentional stop and
 *    clears the persisted active container (zombie-notification protection),
 *  - cancels the shared session notification (404) and the legacy X11 one (405),
 *  - the heavy part covers BOTH guest runtimes — classic PRoot and the
 *    systrap tawcroot launcher (zombie-process protection).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SessionTerminateReceiverTest {

    @Test
    fun killPatternsCoverBothGuestRuntimes() {
        val patterns = SessionTerminateReceiver.sessionTerminateKillPatterns()

        // Classic PRoot launcher cmdline (…/libproot.so -r …).
        assertTrue(
            "classic proot launcher must match a kill pattern",
            patterns.any { "libproot.so".contains(it) }
        )
        // Systrap tawcroot launcher cmdline contains no "proot" — it needs its
        // own pattern or tawcroot guests survive Terminate as zombies.
        assertTrue(
            "tawcroot launcher must match a kill pattern",
            patterns.any { "libtawcroot.so".contains(it) }
        )
        // Display/audio helpers from the original list stay covered.
        listOf("Xvnc", "websockify", "Xwayland", "pulseaudio").forEach {
            assertTrue("pattern $it must stay covered", patterns.contains(it))
        }
        // A blank pattern would make `pkill -9 -f ""` match every process.
        assertTrue("kill patterns must never be blank", patterns.none { it.isBlank() })
    }

    @Test
    fun terminateActionTearsDownSessionStateAndCancelsNotifications() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // Live session state.
        SessionLifecycleGate.setAllowed(context, true)
        SessionLifecycleGate.setUserStopInProgress(context, false)
        context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
            .edit()
            .putString("active_container_id", "c7")
            .commit()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(404, sessionNotification(context))
        nm.notify(405, sessionNotification(context))

        SessionTerminateReceiver().onReceive(
            context,
            Intent(SessionNotificationManager.ACTION_TERMINATE_SESSION)
        )

        // Cheap state steps are synchronous so sticky restarts cannot repost.
        assertFalse("gate must be denied immediately", SessionLifecycleGate.isAllowed(context))
        assertTrue("intentional stop must be marked for death monitors", SessionLifecycleGate.isUserStopInProgress(context))
        assertNull(
            "active container binding must be cleared",
            context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
                .getString("active_container_id", null)
        )
        assertNull("shared session notification (404) must be cancelled", shadowOf(nm).getNotification(404))
        assertNull("legacy X11 notification (405) must be cancelled", shadowOf(nm).getNotification(405))
    }

    @Test
    fun unrelatedActionsLeaveSessionStateUntouched() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        SessionLifecycleGate.setAllowed(context, true)
        SessionLifecycleGate.setUserStopInProgress(context, false)

        SessionTerminateReceiver().onReceive(context, Intent("com.openvm.ACTION_UNRELATED"))

        assertTrue(SessionLifecycleGate.isAllowed(context))
        assertFalse(SessionLifecycleGate.isUserStopInProgress(context))
    }

    private fun sessionNotification(context: Context) =
        NotificationCompat.Builder(context, SessionNotificationManager.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .build()
}
