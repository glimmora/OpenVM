package com.openvm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * StatsPoller thread lifecycle: starting is idempotent, stopping clears the
 * flag and quiesces the loop, and — regression — a fast stop→start sequence
 * must not leave the OLD poller thread looping next to the new one (double
 * `du` probes + duplicate notification churn every cycle).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StatsPollerRestartRaceTest {

    private lateinit var context: Context
    private lateinit var manager: ContainerManager

    /** Cycle records: poller thread name → number of completed cycles. */
    private val cyclesByThread = ConcurrentHashMap<String, Int>()
    private val enteredProvider = AtomicInteger(0)
    private var poller: StatsPoller? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        for (prefsName in listOf("linux_go_containers", "openvm_state", "container_stats_cache")) {
            context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        }
        manager = ContainerManager(context)
    }

    @After
    fun tearDown() {
        poller?.stopStatsPoller()
    }

    private fun newPoller(activeIdProvider: () -> String? = { null }): StatsPoller =
        StatsPoller(
            context = context,
            containerManager = manager,
            containerAdapterProvider = { null },
            activeContainerIdProvider = activeIdProvider,
            isAnySessionRunningProvider = { false },
            updateSessionNotificationCall = { _, _ -> },
            clearSessionNotificationCall = {},
            updateAdapterActiveStateCall = {
                cyclesByThread.merge(Thread.currentThread().name, 1, Int::plus)
            },
            runOnUiThreadCall = { it.run() },
            pollIntervalMs = 25L
        ).also { poller = it }

    private fun totalCycles(): Int = cyclesByThread.values.sum()

    /** Poll until [condition] holds or [timeoutMs] elapses. */
    private fun await(condition: () -> Boolean, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(20)
        }
        return condition()
    }

    @Test
    fun startIsIdempotentWhilePolling() {
        val poller = newPoller()
        poller.startStatsPoller()
        assertTrue("first cycles must run", await({ totalCycles() >= 2 }, 3000))

        poller.startStatsPoller() // already polling — must be a no-op

        assertTrue("more cycles keep coming", await({ totalCycles() >= 5 }, 3000))
        assertEquals(
            "exactly one poller thread may record cycles",
            1,
            cyclesByThread.keys.size
        )
    }

    @Test
    fun stopClearsTheFlagAndQuiescesTheLoop() {
        val poller = newPoller()
        poller.startStatsPoller()
        assertTrue(await({ totalCycles() >= 2 }, 3000))

        poller.stopStatsPoller()
        assertFalse(poller.isPollingStats)

        // Allow one in-flight cycle to drain, then the count must be frozen.
        val atStop = totalCycles()
        Thread.sleep(300)
        val settled = totalCycles()
        Thread.sleep(300)
        assertTrue(
            "no further cycles after stop (atStop=$atStop settled=$settled now=${totalCycles()})",
            settled <= atStop + 1 && totalCycles() <= settled + 1
        )
    }

    @Test
    fun stalePollerThreadExitsAfterAFastStopStartSequence() {
        val gate = CountDownLatch(1)
        val activeIdProvider = {
            enteredProvider.incrementAndGet()
            // Swallow interrupts while gated so the OLD thread is still inside
            // its cycle when stop() and start() race back-to-back.
            while (gate.count > 0L) {
                try {
                    gate.await()
                } catch (_: InterruptedException) {
                }
            }
            null
        }
        val poller = newPoller(activeIdProvider)

        // T1 starts and parks inside its first cycle.
        poller.startStatsPoller()
        assertTrue("first poller must enter its cycle", await({ enteredProvider.get() >= 1 }, 3000))

        // Fast stop→start — exactly the sequence switchToHomeTab produces.
        poller.stopStatsPoller()
        poller.startStatsPoller()
        assertTrue("second poller must enter its cycle", await({ enteredProvider.get() >= 2 }, 3000))

        // Release both threads; T1 may finish its in-flight cycle but must NOT
        // keep looping next to the new poller thread.
        gate.countDown()
        assertTrue(
            "new poller must keep cycling",
            await({ cyclesByThread.values.any { it >= 3 } }, 3000)
        )

        val loopingThreads = cyclesByThread.filterValues { it >= 2 }.keys
        assertEquals(
            "only the newest poller thread may keep looping, got $cyclesByThread",
            1,
            loopingThreads.size
        )
        assertTrue(
            "the looping thread must be the new poller itself",
            loopingThreads.all { cyclesByThread.getOrDefault(it, 0) >= 3 }
        )
    }
}
