package com.openvm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Delete-path cleanup on [ContainerManager.removeContainer]: the record, the
 * per-container settings prefs, the cached stats keys, the stale active-session
 * pointer and the rootfs directory must all go — while sibling containers and
 * their data survive.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ContainerManagerRemoveCleanupTest {

    private lateinit var context: Context
    private lateinit var manager: ContainerManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        for (prefsName in listOf("linux_go_containers", "openvm_state", "container_stats_cache")) {
            context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        }
        manager = ContainerManager(context)
    }

    private fun newRegistered(name: String): ContainerConfig {
        val config = manager.createNewContainer("alpine", "xfce4", "none", emptyList(), customName = name)
        assertTrue(manager.addContainer(config))
        return config
    }

    /** removeContainer deletes the rootfs on a worker thread — poll for it. */
    private fun awaitGone(file: File, timeoutMs: Long = 5000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!file.exists()) return true
            Thread.sleep(25)
        }
        return !file.exists()
    }

    @Test
    fun removeContainerDropsTheRecordAndAllPerContainerData() {
        val config = newRegistered("Doomed")
        val rootfs = File(manager.getContainerRootfsPath(config.id))
        File(rootfs, "etc").mkdirs()
        File(rootfs, "etc/motd").writeText("bye\n")
        context.getSharedPreferences("container_${config.id}_settings", Context.MODE_PRIVATE)
            .edit()
            .putString("setup_name", "Doomed")
            .putString("orientation", "landscape")
            .commit()
        context.getSharedPreferences("container_stats_cache", Context.MODE_PRIVATE)
            .edit()
            .putInt("${config.id}_storage_used", 512)
            .putInt("${config.id}_storage_total", 8192)
            .putInt("${config.id}_ram_used", 256)
            .putInt("${config.id}_ram_total", 4096)
            .putInt("${config.id}_system_storage_used", 1024)
            .putInt("${config.id}_system_ram_used", 512)
            .commit()
        context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
            .edit().putString("active_container_id", config.id).commit()

        manager.removeContainer(config.id)

        assertNull("record must be gone", manager.getContainer(config.id))
        assertTrue(manager.getContainers().isEmpty())
        assertTrue(
            "settings prefs must be cleared",
            context.getSharedPreferences("container_${config.id}_settings", Context.MODE_PRIVATE).all.isEmpty()
        )
        val stats = context.getSharedPreferences("container_stats_cache", Context.MODE_PRIVATE)
        for (suffix in listOf(
            "storage_used", "storage_total", "ram_used", "ram_total",
            "system_storage_used", "system_ram_used"
        )) {
            assertFalse("stats key ${config.id}_$suffix must be removed", stats.contains("${config.id}_$suffix"))
        }
        assertNull(
            "active pointer must be dropped when it named the removed container",
            context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
                .getString("active_container_id", null)
        )
        assertTrue("rootfs directory must be deleted", awaitGone(File(manager.getContainerBasePath(config.id))))
    }

    @Test
    fun removeContainerKeepsSiblingContainersAndTheirData() {
        val doomed = newRegistered("Doomed")
        val keeper = newRegistered("Keeper")
        context.getSharedPreferences("container_${keeper.id}_settings", Context.MODE_PRIVATE)
            .edit().putString("setup_name", "Keeper").commit()
        context.getSharedPreferences("container_stats_cache", Context.MODE_PRIVATE)
            .edit().putInt("${keeper.id}_storage_used", 42).commit()
        context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
            .edit().putString("active_container_id", keeper.id).commit()

        manager.removeContainer(doomed.id)

        assertEquals(listOf(keeper), manager.getContainers())
        assertEquals(
            "Keeper",
            context.getSharedPreferences("container_${keeper.id}_settings", Context.MODE_PRIVATE)
                .getString("setup_name", null)
        )
        assertTrue(
            context.getSharedPreferences("container_stats_cache", Context.MODE_PRIVATE)
                .contains("${keeper.id}_storage_used")
        )
        assertEquals(
            "active pointer for another container must survive",
            keeper.id,
            context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
                .getString("active_container_id", null)
        )
        assertTrue(awaitGone(File(manager.getContainerBasePath(doomed.id))))
        assertTrue(File(manager.getContainerBasePath(keeper.id)).isDirectory)
    }

    @Test
    fun removeContainerToleratesAMissingDirectory() {
        val config = newRegistered("Ghost")
        assertTrue(ContainerManager.safeDeleteRecursively(File(manager.getContainerBasePath(config.id))))

        manager.removeContainer(config.id)

        assertTrue(manager.getContainers().isEmpty())
    }
}
