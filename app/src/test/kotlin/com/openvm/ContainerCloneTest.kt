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
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

/**
 * ContainerManager.cloneContainer: the clone-environment seam — refuses for
 * missing / uninstalled / active / at-limit sources, and on success registers
 * an installed copy with the same identity, copied rootfs, "(copy)" name and
 * duplicated per-container settings.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ContainerCloneTest {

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

    /** Registers a fully installed container backed by a small real rootfs. */
    private fun newInstalledSource(
        userType: String = ContainerConfig.USER_TYPE_SUDO
    ): ContainerConfig {
        val config = manager.createNewContainer(
            distro = "alpine",
            de = "xfce4",
            wm = "none",
            software = listOf("firefox"),
            username = "OpenVM",
            customName = "Alpine Source",
            guiMode = "x11",
            userType = userType
        ).copy(isInstalled = true)
        assertTrue(manager.addContainer(config))
        val rootfs = File(manager.getContainerRootfsPath(config.id))
        assertTrue(rootfs.isDirectory)
        File(rootfs, "root").mkdirs()
        File(rootfs, "root/launch.sh").writeText("#!/bin/sh\nexec sh\n")
        File(rootfs, "etc").mkdirs()
        File(rootfs, "etc/motd").writeText("alpine\n")
        // guest-absolute symlink — the copy must never relativize it
        Files.createSymbolicLink(Paths.get(rootfs.absolutePath, "bin"), Paths.get("/usr/bin"))
        return config
    }

    @Test
    fun refusesUnknownSource() {
        assertNull(manager.cloneContainer("no-such-id") { })
    }

    @Test
    fun refusesSourceNotMarkedInstalled() {
        val config = manager.createNewContainer("alpine", "xfce4", "none", emptyList())
        assertTrue(manager.addContainer(config))
        // rootfs dir was pre-created by addContainer, but setup never finished
        assertNull(manager.cloneContainer(config.id) { })
        assertEquals(1, manager.getContainers().size)
    }

    @Test
    fun refusesSourceWithoutDiskEvidence() {
        val source = newInstalledSource()
        // config still says installed, but the rootfs evidence is gone
        File(manager.getContainerRootfsPath(source.id), "root/launch.sh").delete()
        assertTrue(manager.getContainer(source.id)!!.isInstalled)
        assertNull(manager.cloneContainer(source.id) { })
    }

    @Test
    fun refusesWhileTheSourceSessionIsActive() {
        val source = newInstalledSource()
        context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
            .edit()
            .putString("active_container_id", source.id)
            .commit()
        assertNull("live session must block the clone", manager.cloneContainer(source.id) { })

        // A session on a different container does not block this clone.
        context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
            .edit()
            .putString("active_container_id", "some-other-id")
            .commit()
        assertNotNull(manager.cloneContainer(source.id) { })
    }

    @Test
    fun refusesAtTheContainerLimit() {
        val source = newInstalledSource()
        repeat(19) { index ->
            val filler = manager.createNewContainer(
                "debian",
                "none",
                "none",
                emptyList(),
                customName = "filler$index"
            )
            assertTrue(manager.addContainer(filler))
        }
        assertEquals(20, manager.getContainers().size)
        assertFalse(manager.canAddMore())
        assertNull("container limit must block the clone", manager.cloneContainer(source.id) { })
        assertEquals("no partial registration at the limit", 20, manager.getContainers().size)
    }

    @Test
    fun clonesRootfsAndRegistersAnInstalledCopy() {
        val source = newInstalledSource()
        val progress = mutableListOf<Float>()
        val clone = manager.cloneContainer(source.id, onProgress = { progress.add(it) })

        assertNotNull(clone)
        clone!!
        assertEquals("Alpine Source (copy)", clone.name)
        assertTrue("clone must be usable immediately", clone.isInstalled)
        assertEquals(source.distro, clone.distro)
        assertEquals(source.de, clone.de)
        assertEquals(source.wm, clone.wm)
        assertEquals(source.software, clone.software)
        assertEquals(source.username, clone.username)
        assertEquals(source.guiMode, clone.guiMode)
        assertEquals("identity must survive the clone", source.userType, clone.userType)
        assertFalse("clone needs a fresh id", clone.id == source.id)

        // registered and visible through the manager
        assertEquals(clone, manager.getContainer(clone.id))

        // the rootfs tree was really copied
        val cloneRootfs = File(manager.getContainerRootfsPath(clone.id))
        assertEquals("alpine\n", File(cloneRootfs, "etc/motd").readText())
        assertTrue(File(cloneRootfs, "root/launch.sh").isFile)
        val binLink = Paths.get(cloneRootfs.absolutePath, "bin")
        assertTrue(Files.isSymbolicLink(binLink))
        assertEquals(
            "guest-absolute symlink target survives VERBATIM",
            "/usr/bin",
            Files.readSymbolicLink(binLink).toString()
        )

        // progress is monotonic 0..1
        assertEquals(0f, progress.first())
        assertEquals(1f, progress.last())
        progress.zipWithNext().forEach { (a, b) -> assertTrue("$a <= $b", a <= b) }
    }

    @Test
    fun cloneUsesTheCustomNameWhenProvided() {
        val source = newInstalledSource()
        val clone = manager.cloneContainer(source.id, customName = "Alpine backup") { }
        assertNotNull(clone)
        assertEquals("Alpine backup", clone!!.name)
    }

    @Test
    fun copiesPerContainerSettingsWithAllTypedValues() {
        val source = newInstalledSource(userType = ContainerConfig.USER_TYPE_USER)
        context.getSharedPreferences("container_${source.id}_settings", Context.MODE_PRIVATE)
            .edit()
            .putString("display_name", "Alpine Source")
            .putBoolean("hardware_gpu", true)
            .putInt("resolution_width", 1280)
            .putLong("last_session_ms", 1_700_000_000_000L)
            .putFloat("ui_scale", 1.5f)
            .putStringSet("pinned_snippets", setOf("alpha", "beta"))
            .commit()

        val clone = manager.cloneContainer(source.id) { }
        assertNotNull(clone)
        val clonePrefs = context.getSharedPreferences(
            "container_${clone!!.id}_settings",
            Context.MODE_PRIVATE
        )
        assertEquals("Alpine Source", clonePrefs.getString("display_name", null))
        assertEquals(true, clonePrefs.getBoolean("hardware_gpu", false))
        assertEquals(1280, clonePrefs.getInt("resolution_width", 0))
        assertEquals(1_700_000_000_000L, clonePrefs.getLong("last_session_ms", 0L))
        assertEquals(1.5f, clonePrefs.getFloat("ui_scale", 0f))
        assertEquals(
            setOf("alpha", "beta"),
            clonePrefs.getStringSet("pinned_snippets", null)
        )
        // restricted-user identity survives the clone
        assertEquals(ContainerConfig.USER_TYPE_USER, clone.userType)
        assertTrue(clone.isUserMode())
    }

    @Test
    fun cancelledCloneIsNotRegisteredAndLeavesNoDirectoryBehind() {
        val source = newInstalledSource()
        val containersDir = File(context.filesDir, "containers")
        val before = manager.getContainers().size

        val clone = manager.cloneContainer(source.id) { fraction ->
            if (fraction >= 0.2f) throw ContainerCloneOps.CloneCancelledException()
        }

        assertNull(clone)
        assertEquals("cancelled clone must not register", before, manager.getContainers().size)
        val leftovers = (containersDir.list()?.toList() ?: emptyList()) - source.id
        assertTrue("no half-copied clone dirs may survive: $leftovers", leftovers.isEmpty())
    }
}
