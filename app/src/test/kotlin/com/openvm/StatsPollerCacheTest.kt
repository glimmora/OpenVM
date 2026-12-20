package com.openvm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Stats cache lifecycle on [StatsPoller]: save/load round trip through the
 * card controller adapter, cache removal, and the post-install seeding that
 * pushes device storage totals before the first `du` measurement lands.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StatsPollerCacheTest {

    private lateinit var context: Context
    private lateinit var manager: ContainerManager
    private lateinit var adapter: ContainerCardController

    private val listener = object : ContainerCardController.ContainerActionListener {
        override fun onLaunchGui(container: ContainerConfig) {}
        override fun onLaunchShell(container: ContainerConfig) {}
        override fun onInstall(container: ContainerConfig) {}
        override fun onSettings(container: ContainerConfig) {}
        override fun onDelete(container: ContainerConfig) {}
        override fun onTerminate(container: ContainerConfig) {}
        override fun onAbortInstall(container: ContainerConfig) {}
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        for (prefsName in listOf("linux_go_containers", "container_stats_cache")) {
            context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        }
        manager = ContainerManager(context)
        adapter = ContainerCardController(emptyList(), listener)
    }

    private fun newPoller(): StatsPoller = StatsPoller(
        context = context,
        containerManager = manager,
        containerAdapterProvider = { adapter },
        activeContainerIdProvider = { null },
        isAnySessionRunningProvider = { false },
        updateSessionNotificationCall = { _, _ -> },
        clearSessionNotificationCall = {},
        updateAdapterActiveStateCall = {},
        runOnUiThreadCall = { it.run() }
    )

    private fun newRegisteredContainer(name: String): ContainerConfig {
        val config = manager.createNewContainer("alpine", "xfce4", "none", emptyList(), customName = name)
        assertTrue(manager.addContainer(config))
        return config
    }

    @Test
    fun saveStatsToCacheWritesTheSixKeysForTheContainer() {
        val poller = newPoller()
        val config = newRegisteredContainer("Alpha")

        poller.saveStatsToCache(config.id, 111, 222, 33, 44, 55, 66)

        val prefs = context.getSharedPreferences("container_stats_cache", Context.MODE_PRIVATE)
        assertEquals(111, prefs.getInt("${config.id}_storage_used", -1))
        assertEquals(222, prefs.getInt("${config.id}_storage_total", -1))
        assertEquals(33, prefs.getInt("${config.id}_ram_used", -1))
        assertEquals(44, prefs.getInt("${config.id}_ram_total", -1))
        assertEquals(55, prefs.getInt("${config.id}_system_storage_used", -1))
        assertEquals(66, prefs.getInt("${config.id}_system_ram_used", -1))
        // Saving to the cache does not push into the adapter on its own.
        assertNull(adapter.getStats(config.id))
    }

    @Test
    fun loadCachedStatsPushesCachedValuesIntoTheAdapter() {
        val poller = newPoller()
        val cached = newRegisteredContainer("Cached")
        val uncached = newRegisteredContainer("Uncached")
        poller.saveStatsToCache(cached.id, 111, 222, 33, 44, 55, 66)

        poller.loadCachedStats()

        val stats = adapter.getStats(cached.id)
        assertNotNull("cached container must be hydrated", stats)
        stats!!
        assertEquals(111, stats.storageUsedMB)
        assertEquals(222, stats.storageTotalMB)
        assertEquals(33, stats.ramUsedMB)
        assertEquals(44, stats.ramTotalMB)
        assertEquals(55, stats.systemUsedStorageMB)
        assertEquals(66, stats.systemUsedRamMB)
        assertNull("containers without cache stay untouched", adapter.getStats(uncached.id))
    }

    @Test
    fun removeStatsFromCacheClearsAllSixKeys() {
        val poller = newPoller()
        val config = newRegisteredContainer("Alpha")
        poller.saveStatsToCache(config.id, 1, 2, 3, 4, 5, 6)

        poller.removeStatsFromCache(config.id)

        val prefs = context.getSharedPreferences("container_stats_cache", Context.MODE_PRIVATE)
        for (suffix in listOf(
            "storage_used", "storage_total", "ram_used", "ram_total",
            "system_storage_used", "system_ram_used"
        )) {
            assertFalse("key ${config.id}_$suffix must be gone", prefs.contains("${config.id}_$suffix"))
        }
    }

    @Test
    fun seedSystemStoragePushesTotalsIntoAdapterAndCache() {
        val poller = newPoller()
        val config = newRegisteredContainer("Fresh")

        poller.seedSystemStorageForContainer(config.id)

        val stats = adapter.getStats(config.id)
        assertNotNull("seeding must reach the adapter", stats)
        stats!!
        assertEquals("container size is 0 until the first du pass", 0, stats.storageUsedMB)
        assertTrue("storage total is at least 1 MB", stats.storageTotalMB >= 1)
        assertTrue("used device storage never negative", stats.systemUsedStorageMB >= 0)
        assertEquals(0, stats.ramUsedMB)
        assertEquals(0, stats.ramTotalMB)
        assertEquals(0, stats.systemUsedRamMB)

        val prefs = context.getSharedPreferences("container_stats_cache", Context.MODE_PRIVATE)
        assertTrue(prefs.contains("${config.id}_storage_total"))
        assertEquals(
            "adapter and cache agree on the total",
            stats.storageTotalMB,
            prefs.getInt("${config.id}_storage_total", -1)
        )
    }
}
