package com.openvm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Container record creation & persistence on [ContainerManager]: add/update/
 * markInstalled/reconcile round trips, the 20-container limit, corrupted
 * registry recovery, install-evidence probes, and the legacy single-rootfs
 * migration into the container system.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ContainerManagerPersistenceTest {

    private lateinit var context: Context
    private lateinit var manager: ContainerManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("linux_go_containers", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
            .edit().clear().commit()
        manager = ContainerManager(context)
    }

    private fun newConfig(name: String = "Alpine Test"): ContainerConfig =
        manager.createNewContainer("alpine", "xfce4", "none", emptyList(), customName = name)

    @Test
    fun addContainerPersistsRecordAndPrecreatesRootfsDirectory() {
        val config = newConfig()
        assertTrue(manager.addContainer(config))

        assertEquals(listOf(config), manager.getContainers())
        assertEquals(config, manager.getContainer(config.id))
        val rootfs = File(manager.getContainerRootfsPath(config.id))
        assertTrue("addContainer must pre-create the rootfs dir", rootfs.isDirectory)
    }

    @Test
    fun addContainerRefusesTheTwentyFirstContainer() {
        repeat(20) { index ->
            assertTrue("container $index must register", manager.addContainer(newConfig("c$index")))
        }
        assertFalse(manager.canAddMore())
        assertFalse("the limit is 20 containers", manager.addContainer(newConfig("overflow")))
        assertEquals(20, manager.getContainers().size)
    }

    @Test
    fun updateContainerReplacesTheRecordAndIgnoresUnknownIds() {
        val config = newConfig()
        assertTrue(manager.addContainer(config))

        manager.updateContainer(config.copy(name = "Renamed"))
        assertEquals("Renamed", manager.getContainer(config.id)?.name)

        val before = manager.getContainers()
        manager.updateContainer(config.copy(id = "missing", name = "Ghost"))
        assertEquals("unknown ids must not create records", before, manager.getContainers())
    }

    @Test
    fun markInstalledFlipsTheFlagAndPersistsIt() {
        val config = newConfig()
        assertTrue(manager.addContainer(config))
        assertFalse(manager.getContainer(config.id)!!.isInstalled)

        val after = manager.markInstalled(config.id)
        assertTrue(after.first { it.id == config.id }.isInstalled)
        assertTrue(manager.getContainer(config.id)!!.isInstalled)
    }

    @Test
    fun markInstalledLeavesTheListUntouchedForUnknownIds() {
        val config = newConfig()
        assertTrue(manager.addContainer(config))

        val after = manager.markInstalled("no-such-id")
        assertEquals(manager.getContainers(), after)
        assertFalse(manager.getContainer(config.id)!!.isInstalled)
    }

    @Test
    fun reconcileInstalledFlagsPromotesContainersWithDiskEvidence() {
        val config = newConfig()
        assertTrue(manager.addContainer(config))
        val rootfs = File(manager.getContainerRootfsPath(config.id))
        File(rootfs, "root").mkdirs()
        File(rootfs, "root/launch.sh").writeText("#!/bin/sh\n")

        assertTrue(manager.reconcileInstalledFlags())
        assertTrue(manager.getContainer(config.id)!!.isInstalled)
        assertFalse("second pass has nothing left to promote", manager.reconcileInstalledFlags())
    }

    @Test
    fun reconcileInstalledFlagsIgnoresContainersWithoutEvidence() {
        val config = newConfig()
        assertTrue(manager.addContainer(config))

        assertFalse(manager.reconcileInstalledFlags())
        assertFalse(manager.getContainer(config.id)!!.isInstalled)
    }

    @Test
    fun corruptedRegistryJsonDegradesToEmptyListAndRecoversOnNextAdd() {
        context.getSharedPreferences("linux_go_containers", Context.MODE_PRIVATE)
            .edit().putString("containers", "!!!not json!!!").commit()
        assertTrue(manager.getContainers().isEmpty())

        val config = newConfig()
        assertTrue(manager.addContainer(config))
        assertEquals(listOf(config), manager.getContainers())
    }

    @Test
    fun isContainerInstalledDetectsLaunchScriptLauncherAndDesktopEvidence() {
        val config = newConfig()
        assertTrue(manager.addContainer(config))
        val rootfs = File(manager.getContainerRootfsPath(config.id))

        assertFalse("empty rootfs is not installed", manager.isContainerInstalled(config.id))

        File(rootfs, "usr/local/bin").mkdirs()
        File(rootfs, "usr/local/bin/openvm-launch").writeText("#!/bin/sh\n")
        assertTrue("openvm-launch counts as evidence", manager.isContainerInstalled(config.id))

        File(rootfs, "usr/local/bin/openvm-launch").delete()
        File(rootfs, "bin").mkdirs()
        File(rootfs, "bin/busybox").writeText("#!/bin/sh\n")
        assertFalse("a shell alone is not enough", manager.isContainerInstalled(config.id))

        File(rootfs, "usr/bin").mkdirs()
        File(rootfs, "usr/bin/xfce4-session").writeText("#!/bin/sh\n")
        assertTrue("shell + desktop binary counts as evidence", manager.isContainerInstalled(config.id))
    }

    @Test
    fun isAnyContainerInstalledRequiresAReadyContainer() {
        assertFalse(manager.isAnyContainerInstalled())

        val config = newConfig()
        assertTrue(manager.addContainer(config))
        manager.updateContainer(config.copy(isInstalled = true))
        assertFalse("flag without disk evidence is not ready", manager.isAnyContainerInstalled())

        val rootfs = File(manager.getContainerRootfsPath(config.id))
        File(rootfs, "root").mkdirs()
        File(rootfs, "root/launch.sh").writeText("#!/bin/sh\n")
        assertTrue(manager.isAnyContainerInstalled())
    }

    @Test
    fun migrateLegacyIfNeededMovesTheLegacyRootfsIntoAContainer() {
        val legacy = File(context.filesDir, "rootfs")
        File(legacy, "root").mkdirs()
        File(legacy, "root/launch.sh").writeText("#!/bin/sh\n")
        context.getSharedPreferences("openvm_settings", Context.MODE_PRIVATE)
            .edit().putString("setup_name", "Legacy Box").commit()

        manager.migrateLegacyIfNeeded()

        assertFalse("legacy dir must be moved away", legacy.exists())
        val containers = manager.getContainers()
        assertEquals(1, containers.size)
        val migrated = containers.first()
        assertEquals("Legacy Box", migrated.name)
        assertEquals("alpine", migrated.distro)
        assertEquals("xfce4", migrated.de)
        assertTrue(migrated.isInstalled)
        val rootfs = File(manager.getContainerRootfsPath(migrated.id))
        assertTrue(File(rootfs, "root/launch.sh").isFile)
    }

    @Test
    fun migrateLegacyIfNeededDefaultsTheNameWhenSetupNameIsBlank() {
        val legacy = File(context.filesDir, "rootfs")
        legacy.mkdirs()

        manager.migrateLegacyIfNeeded()

        val migrated = manager.getContainers().single()
        assertEquals("Alpine / XFCE", migrated.name)
        assertFalse("no launch.sh means not installed", migrated.isInstalled)
    }

    @Test
    fun migrateLegacyIfNeededIsANoOpWithoutALegacyRootfs() {
        manager.migrateLegacyIfNeeded()
        assertTrue(manager.getContainers().isEmpty())
    }

    @Test
    fun migrateLegacyIfNeededKeepsExistingContainersUntouched() {
        val config = newConfig()
        assertTrue(manager.addContainer(config))
        val legacy = File(context.filesDir, "rootfs")
        legacy.mkdirs()

        manager.migrateLegacyIfNeeded()

        assertEquals(listOf(config), manager.getContainers())
        assertTrue("legacy rootfs must stay in place", legacy.isDirectory)
    }

    @Test
    fun createNewContainerAppliesDefaultsAndCustomNames() {
        val auto = manager.createNewContainer("debian", "mate", "openbox", listOf("firefox"))
        assertEquals("Debian / MATE", auto.name)
        assertEquals("OpenVM", auto.username)
        assertFalse(auto.isInstalled)
        assertFalse(auto.installRecommends)
        assertEquals("x11", auto.guiMode)
        assertEquals(ContainerConfig.USER_TYPE_SUDO, auto.userType)

        val custom = manager.createNewContainer(
            "ubuntu", "none", "none", emptyList(),
            username = "root",
            customName = "Custom",
            installRecommends = true,
            guiMode = "wayland",
            userType = ContainerConfig.USER_TYPE_USER
        )
        assertEquals("Custom", custom.name)
        assertEquals("root", custom.username)
        assertTrue(custom.installRecommends)
        assertEquals("wayland", custom.guiMode)
        assertEquals(ContainerConfig.USER_TYPE_USER, custom.userType)
    }
}
