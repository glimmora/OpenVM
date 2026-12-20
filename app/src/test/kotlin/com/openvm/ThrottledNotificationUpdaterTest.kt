package com.openvm

import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.TimeUnit

/**
 * Rate limiting for install-progress notifications (Samsung One UI status-bar
 * clock freeze): rapid updates coalesce into one post per min-interval that
 * always carries the LATEST snapshot, force / 100 % bypass the throttle, and
 * flush/reset/cancel behave on service stop.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class ThrottledNotificationUpdaterTest {

    private val posted = mutableListOf<Triple<String, Int, Boolean>>()

    @Before
    fun setUp() {
        posted.clear()
    }

    @Test
    fun firstUpdatePostsImmediately() {
        val updater = newUpdater()
        updater.update("Downloading (v1.0): 1%", 1)
        assertEquals(1, posted.size)
        assertEquals("Downloading (v1.0): 1%", posted.last().first)
    }

    @Test
    fun rapidUpdatesCoalesceUntilMinIntervalElapses() {
        val updater = newUpdater()
        updater.update("Downloading (v1.0): 10%", 10) // immediate
        repeat(10) { i ->
            updater.update("Downloading (v1.0): ${11 + i}%", 11 + i)
        }
        assertEquals("no notification spam inside the min interval", 1, posted.size)

        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)

        assertEquals("exactly one coalesced post after the interval", 2, posted.size)
        assertEquals("latest snapshot wins", "Downloading (v1.0): 20%", posted.last().first)
        assertEquals(20, posted.last().second)
    }

    @Test
    fun forcedUpdatesBypassTheThrottle() {
        val updater = newUpdater()
        updater.update("phase a", 5)
        updater.update("phase b", 6, deterministic = true, force = true)
        assertEquals(2, posted.size)
        assertEquals("phase b", posted.last().first)
    }

    @Test
    fun completionAlwaysFlushesImmediately() {
        val updater = newUpdater()
        updater.update("half", 50) // immediate
        updater.update("almost", 51) // pending
        updater.update("done", 100) // >= 100 → immediate
        assertEquals(2, posted.size)
        assertEquals("done", posted.last().first)
        assertEquals(100, posted.last().second)
    }

    @Test
    fun flushPushesThePendingSnapshot() {
        val updater = newUpdater()
        updater.update("a", 10)
        updater.update("b", 20)
        updater.flush()
        assertEquals(2, posted.size)
        assertEquals("b", posted.last().first)
        assertEquals(20, posted.last().second)
    }

    @Test
    fun resetDropsPendingUpdates() {
        val updater = newUpdater()
        updater.update("a", 10)
        updater.update("b", 20)
        updater.reset()
        updater.flush()
        assertEquals(1, posted.size)
    }

    @Test
    fun cancelPendingDropsPendingButFutureUpdatesStillPost() {
        val updater = newUpdater()
        updater.update("a", 10)
        updater.update("b", 20)
        updater.cancelPending()
        updater.flush()
        assertEquals(1, posted.size)

        updater.update("c", 30)
        // The post-cancel update coalesces behind the min interval like any other:
        // cancelPending drops the pending snapshot, it must not kill future posts.
        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
        assertEquals("updates after cancelPending still post", 2, posted.size)
        assertEquals("c", posted.last().first)
    }

    @Test
    fun progressIsClampedToTheNotificationRange() {
        val updater = newUpdater()
        updater.update("over", 150)
        assertEquals(100, posted.last().second)
        updater.update("under", -5)
        // The clamped snapshot coalesces behind the min interval like any other
        // update; run the deferred flush before asserting the posted value.
        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
        assertEquals(0, posted.last().second)
    }

    @Test
    fun progressBroadcasterDeliversFirstTickAndLatestSnapshot() {
        val broadcasts = mutableListOf<Triple<String, Int, Pair<Long, Long>>>()
        val broadcaster = ThrottledProgressBroadcaster(minIntervalMs = 100) { fileName, progress, current, total ->
            broadcasts.add(Triple(fileName, progress, current to total))
        }
        // Move the shadow clock off 0 so the "never broadcast" sentinel no
        // longer collides with the current time.
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)

        broadcaster.update("rootfs.tar.xz", 1, 100L, 1000L) // immediate
        broadcaster.update("rootfs.tar.xz", 2, 200L, 1000L) // coalesced
        assertEquals("no broadcast spam inside the min interval", 1, broadcasts.size)

        broadcaster.flush()
        assertEquals(2, broadcasts.size)
        assertEquals("rootfs.tar.xz", broadcasts.last().first)
        assertEquals(2, broadcasts.last().second)
        assertEquals(200L to 1000L, broadcasts.last().third)
    }

    @Test
    fun progressBroadcasterResetDropsPending() {
        val broadcasts = mutableListOf<String>()
        val broadcaster = ThrottledProgressBroadcaster(minIntervalMs = 100) { fileName, _, _, _ ->
            broadcasts.add(fileName)
        }
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)

        broadcaster.update("rootfs.tar.xz", 1, 1L, 10L) // immediate
        broadcaster.update("rootfs.tar.xz", 2, 2L, 10L) // pending
        assertEquals(1, broadcasts.size)

        broadcaster.reset()
        broadcaster.flush()
        assertEquals("reset must drop the pending tick", 1, broadcasts.size)
    }

    private fun newUpdater() = ThrottledNotificationUpdater(
        minIntervalMs = 500L,
        maxIntervalMs = 1500L
    ) { message, progress, deterministic ->
        posted.add(Triple(message, progress, deterministic))
    }
}
