package com.openvm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * [ContainerManager.cloneContainer] Result-contract overload (used by the card
 * overflow menu): refusal cases (missing source / no rootfs / install in
 * flight) and the success contract — fresh id, "(copy)" naming with trims,
 * identity + provisioning carried over, installFailed reset, settings copied
 * (all types incl. StringSet), stats starting clean, atomic staging removed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ContainerCloneResultApiTest {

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

    /** Installed source container with a small real rootfs + seeded extras. */
    private fun newSource(): ContainerConfig {
        val config = manager.createNewContainer(
            "debian", "xfce4", "none", listOf("firefox"),
            customName = "Debian Source",
            guiMode = "x11",
            userType = ContainerConfig.USER_TYPE_USER
        ).copy(
            isInstalled = true,
            installFailed = true,
            defaultUser = "openvm",
            hostname = "debby",
            defaultShell = "/bin/bash",
            accountProvisioned = true,
            rootPasswordSet = true
        )
        assertTrue(manager.addContainer(config))
        val rootfs = File(manager.getContainerRootfsPath(config.id))
        File(rootfs, "root").mkdirs()
        File(rootfs, "root/launch.sh").writeText("#!/bin/sh\nexec sh\n")
        File(rootfs, "etc").mkdirs()
        File(rootfs, "etc/motd").writeText("debian\n")
        context.getSharedPreferences("container_${config.id}_settings", Context.MODE_PRIVATE)
            .edit()
            .putString("setup_name", "Debian Source")
            .putBoolean("big_screen_ready", true)
            .putInt("resolution_width", 1280)
            .putStringSet("pinned_snippets", setOf("alpha", "beta"))
            .commit()
        context.getSharedPreferences("container_stats_cache", Context.MODE_PRIVATE)
            .edit().putInt("${config.id}_storage_used", 123).commit()
        return config
    }

    @Test
    fun failsForAnUnknownSourceContainer() {
        val result = manager.cloneContainer("no-such-id")
        assertTrue(result.isFailure)
        assertEquals("Container not found", result.exceptionOrNull()?.message)
    }

    @Test
    fun failsWhenTheSourceHasNoRootfsDirectory() {
        val source = newSource()
        assertTrue(ContainerManager.safeDeleteRecursively(File(manager.getContainerBasePath(source.id))))

        val result = manager.cloneContainer(source.id)
        assertTrue(result.isFailure)
        assertEquals(
            "The container has no filesystem to clone yet",
            result.exceptionOrNull()?.message
        )
    }

    @Test
    fun failsWhileAnInstallOrRestoreOperationIsRunning() {
        val source = newSource()
        SetupForegroundService.isRunningStatic = true
        try {
            val result = manager.cloneContainer(source.id)
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()?.message?.contains("install/backup") == true)
            assertEquals("no clone may be registered", 1, manager.getContainers().size)
        } finally {
            SetupForegroundService.isRunningStatic = false
        }
    }

    @Test
    fun clonesIntoAFreshRegisteredContainerWithCopiedSettings() {
        val source = newSource()
        val before = System.currentTimeMillis()

        val result = manager.cloneContainer(source.id)

        assertTrue("clone should succeed: ${result.exceptionOrNull()}", result.isSuccess)
        val cloneId = result.getOrThrow()
        assertNotEquals(source.id, cloneId)

        val clone = manager.getContainer(cloneId)
        assertNotNull("clone must be registered", clone)
        clone!!
        assertEquals("Debian Source (copy)", clone.name)
        assertEquals(source.distro, clone.distro)
        assertEquals(source.de, clone.de)
        assertEquals(source.wm, clone.wm)
        assertEquals(source.username, clone.username)
        assertEquals(source.software, clone.software)
        assertEquals(source.guiMode, clone.guiMode)
        assertEquals("identity survives the clone", source.userType, clone.userType)
        assertEquals("provisioning fields travel with the clone", "openvm", clone.defaultUser)
        assertEquals("debby", clone.hostname)
        assertEquals("/bin/bash", clone.defaultShell)
        assertTrue(clone.accountProvisioned)
        assertTrue(clone.rootPasswordSet)
        assertFalse("installFailed is reset on the clone", clone.installFailed)
        assertTrue("clone keeps the installed state", clone.isInstalled)
        assertTrue("fresh createdAt", clone.createdAt >= before)

        // The rootfs was really copied and the atomic staging dir is gone.
        val cloneRootfs = File(manager.getContainerRootfsPath(cloneId))
        assertEquals("debian\n", File(cloneRootfs, "etc/motd").readText())
        assertTrue(File(cloneRootfs, "root/launch.sh").isFile)
        assertFalse(
            "staging dir must not survive",
            File(context.filesDir, "containers/.cloning-tmp-$cloneId").exists()
        )

        // Per-container settings copied, including StringSet values.
        val clonePrefs = context.getSharedPreferences("container_${cloneId}_settings", Context.MODE_PRIVATE)
        assertEquals("Debian Source", clonePrefs.getString("setup_name", null))
        assertEquals(true, clonePrefs.getBoolean("big_screen_ready", false))
        assertEquals(1280, clonePrefs.getInt("resolution_width", 0))
        assertEquals(setOf("alpha", "beta"), clonePrefs.getStringSet("pinned_snippets", null))

        // Stats start clean for the clone; source stats are untouched.
        val stats = context.getSharedPreferences("container_stats_cache", Context.MODE_PRIVATE)
        assertFalse(stats.contains("${cloneId}_storage_used"))
        assertEquals(123, stats.getInt("${source.id}_storage_used", 0))
    }

    @Test
    fun customNamesAreTrimmedAndBlankNamesFallBackToTheCopySuffix() {
        val source = newSource()

        val trimmed = manager.cloneContainer(source.id, "  My Copy  ")
        assertEquals("My Copy", manager.getContainer(trimmed.getOrThrow())?.name)

        val blank = manager.cloneContainer(source.id, "   ")
        assertEquals(
            "Debian Source (copy)",
            manager.getContainer(blank.getOrThrow())?.name
        )
    }
}
