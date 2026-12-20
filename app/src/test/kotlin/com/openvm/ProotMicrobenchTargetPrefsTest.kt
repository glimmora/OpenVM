package com.openvm

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * Bench target selection: only installed containers with a guest shell are
 * offered; the preferred-target pref wins; a stale pref falls back to the
 * first target; blank names degrade to "distro / de".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ProotMicrobenchTargetPrefsTest {

    private val ctx get() = RuntimeEnvironment.getApplication()
    private val created = mutableListOf<String>()

    @After
    fun cleanUp() {
        val cm = ContainerManager(ctx)
        created.forEach { cm.removeContainer(it) }
        ctx.getSharedPreferences("openvm_microbench", android.content.Context.MODE_PRIVATE)
            .edit().clear().commit()
        created.clear()
    }

    private fun addInstalledContainer(
        id: String,
        name: String,
        distro: String,
        de: String,
    ) {
        val cm = ContainerManager(ctx)
        assertTrue(cm.addContainer(installableConfig(id, name, distro, de)))
        created.add(id)
        val root = File(cm.getContainerRootfsPath(id)).apply {
            deleteRecursively()
            mkdirs()
        }
        File(root, "bin").mkdirs()
        Files.createSymbolicLink(File(root, "bin/sh").toPath(), File("/bin/busybox").toPath())
    }

    private fun installableConfig(
        id: String,
        name: String,
        distro: String,
        de: String,
    ) = ContainerConfig(
        id = id,
        distro = distro,
        de = de,
        wm = "none",
        name = name,
        username = "OpenVM",
        software = emptyList(),
        createdAt = System.currentTimeMillis(),
        isInstalled = true
    )

    @Test
    fun noTargetsWhenNoContainerIsInstalled() {
        assertTrue(ProotMicrobench.listTargets(ctx).isEmpty())
        assertNull(ProotMicrobench.pickTarget(ctx))
    }

    @Test
    fun listTargetsSkipsNotInstalledContainers() {
        val cm = ContainerManager(ctx)
        val cfg = installableConfig(
            "bench_not_installed_${System.nanoTime()}",
            "Half-baked",
            "debian",
            "xfce4"
        ).copy(isInstalled = false)
        assertTrue(cm.addContainer(cfg))
        created.add(cfg.id)
        val root = File(cm.getContainerRootfsPath(cfg.id)).apply {
            deleteRecursively()
            mkdirs()
        }
        File(root, "bin").mkdirs()
        Files.createSymbolicLink(File(root, "bin/sh").toPath(), File("/bin/busybox").toPath())
        assertTrue(ProotMicrobench.listTargets(ctx).none { it.containerId == cfg.id })
    }

    @Test
    fun pickTargetPrefersExplicitThenSavedThenFirst() {
        addInstalledContainer("bench_pick_a_${System.nanoTime()}", "Alpha", "debian", "xfce4")
        addInstalledContainer("bench_pick_b_${System.nanoTime()}", "Beta", "alpine", "mate")
        val targets = ProotMicrobench.listTargets(ctx)
        assertEquals(2, targets.size)

        // No preference yet → first target.
        assertEquals(targets.first().containerId, ProotMicrobench.pickTarget(ctx)!!.containerId)

        // Explicit containerId wins over the saved preference.
        val second = targets[1]
        ProotMicrobench.setPreferredTargetId(ctx, targets.first().containerId)
        assertEquals(second.containerId, ProotMicrobench.pickTarget(ctx, second.containerId)!!.containerId)

        // Saved preference is remembered.
        ProotMicrobench.setPreferredTargetId(ctx, second.containerId)
        assertEquals(second.containerId, ProotMicrobench.pickTarget(ctx)!!.containerId)
        assertEquals(second.containerId, ProotMicrobench.getPreferredTargetId(ctx))

        // Stale preference falls back to the first target.
        ProotMicrobench.setPreferredTargetId(ctx, "deleted-container-id")
        assertEquals(targets.first().containerId, ProotMicrobench.pickTarget(ctx)!!.containerId)
    }

    @Test
    fun blankNameFallsBackToDistroAndDe() {
        val id = "bench_named_${System.nanoTime()}"
        addInstalledContainer(id, "  ", "arch", "lxqt")
        val target = ProotMicrobench.listTargets(ctx).firstOrNull { it.containerId == id }
        assertNotNull(target)
        assertEquals("arch / lxqt", target!!.displayName)
    }

    @Test
    fun blankNameAndBlankDistroFallBackToContainerId() {
        val id = "bench_anon_${System.nanoTime()}"
        addInstalledContainer(id, "", "", "")
        val target = ProotMicrobench.listTargets(ctx).firstOrNull { it.containerId == id }
        assertNotNull(target)
        assertEquals(id, target!!.displayName)
    }
}
