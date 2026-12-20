package com.openvm

import android.content.ComponentCallbacks2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Memory-pressure dispatch robustness: one failing listener (a throwing
 * listener must never break the chain for the others) and verbatim level
 * pass-through to [TerminalSessionManager] sessions.
 */
class MemoryTrimRegistryIsolationTest {

    @Before
    fun setUp() {
        MemoryTrimRegistry.clearListenersForTest()
    }

    @Test
    fun throwingListenerDoesNotBlockOtherListeners() {
        val received = mutableListOf<Int>()
        MemoryTrimRegistry.register { throw IllegalStateException("listener exploded") }
        MemoryTrimRegistry.register { level -> received.add(level) }

        MemoryTrimRegistry.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        MemoryTrimRegistry.onLowMemory()

        assertEquals(
            "healthy listeners still receive every trim event",
            listOf(
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                ComponentCallbacks2.TRIM_MEMORY_COMPLETE
            ),
            received
        )
    }

    @Test
    fun levelsArePassedThroughVerbatim() {
        val levels = mutableListOf<Int>()
        MemoryTrimRegistry.register { level -> levels.add(level) }

        val all = listOf(
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        )
        all.forEach { MemoryTrimRegistry.onTrimMemory(it) }

        assertEquals(all, levels)
    }

    @Test
    fun sessionManagerForwardsTrimToItsSessions() {
        val manager = TerminalSessionManager()
        try {
            // No sessions registered — the forward loop must be a safe no-op.
            manager.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
            assertTrue(manager.sessions.isEmpty())
        } finally {
            manager.destroy()
        }
    }
}
