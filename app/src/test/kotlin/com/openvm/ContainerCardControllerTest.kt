package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [ContainerCardController] state contract used by both the legacy activity
 * adapter and the Compose bridge: install-progress bookkeeping (monotonic
 * percent, reset on install-id change) and the per-container stats map.
 */
class ContainerCardControllerTest {

    private val listener = object : ContainerCardController.ContainerActionListener {
        override fun onLaunchGui(container: ContainerConfig) {}
        override fun onLaunchShell(container: ContainerConfig) {}
        override fun onInstall(container: ContainerConfig) {}
        override fun onSettings(container: ContainerConfig) {}
        override fun onDelete(container: ContainerConfig) {}
        override fun onTerminate(container: ContainerConfig) {}
        override fun onAbortInstall(container: ContainerConfig) {}
    }

    private fun newController() = ContainerCardController(emptyList(), listener)

    @Test
    fun freshControllerHasNoInstallState() {
        val controller = newController()
        assertNull(controller.getInstallingContainerId())
        assertEquals("", controller.getInstallProgressMessage())
        assertEquals(-1, controller.getInstallProgressPercent())
    }

    @Test
    fun setInstallingContainerResetsProgressForANewRun() {
        val controller = newController()
        controller.setInstallingContainer("c1")
        assertEquals("c1", controller.getInstallingContainerId())
        assertEquals("Preparing...", controller.getInstallProgressMessage())
        assertEquals(-1, controller.getInstallProgressPercent())

        controller.updateInstallProgress("Downloading rootfs", 80)
        assertEquals(80, controller.getInstallProgressPercent())

        // A new install run never inherits progress from the previous one.
        controller.setInstallingContainer("c2")
        assertEquals("Preparing...", controller.getInstallProgressMessage())
        assertEquals(-1, controller.getInstallProgressPercent())

        // Clearing (install finished / aborted) blanks the message.
        controller.setInstallingContainer(null)
        assertNull(controller.getInstallingContainerId())
        assertEquals("", controller.getInstallProgressMessage())
        assertEquals(-1, controller.getInstallProgressPercent())
    }

    @Test
    fun installProgressPercentIsMonotonic() {
        val controller = newController()
        controller.setInstallingContainer("c1")

        controller.updateInstallProgress("phase 1", 50)
        assertEquals(50, controller.getInstallProgressPercent())

        // A late/out-of-order lower update must never reverse the bar.
        controller.updateInstallProgress("phase 0 (stale)", 30)
        assertEquals(50, controller.getInstallProgressPercent())
        assertEquals("message still updates", "phase 0 (stale)", controller.getInstallProgressMessage())

        controller.updateInstallProgress("phase 2", 100)
        assertEquals(100, controller.getInstallProgressPercent())

        controller.updateInstallProgress("phase 3 (late)", 90)
        assertEquals("percent never decreases", 100, controller.getInstallProgressPercent())
    }

    @Test
    fun indeterminateAndOutOfRangePercentValuesAreHandled() {
        val controller = newController()
        controller.setInstallingContainer("c1")

        // Indeterminate -1 before any real value.
        controller.updateInstallProgress("starting", -1)
        assertEquals(-1, controller.getInstallProgressPercent())

        // First real value locks the bar in.
        controller.updateInstallProgress("downloading", 5)
        assertEquals(5, controller.getInstallProgressPercent())

        // A later indeterminate tick does not wipe the real value.
        controller.updateInstallProgress("unpacking", -1)
        assertEquals(5, controller.getInstallProgressPercent())

        // Out-of-range values are rejected outright.
        controller.updateInstallProgress("boom", 150)
        assertEquals(5, controller.getInstallProgressPercent())
    }

    @Test
    fun updateStatsStoresTheLatestSnapshotPerContainer() {
        val controller = newController()
        assertNull(controller.getStats("c1"))

        controller.updateStats("c1", 100, 200, 10, 20, 30, 40)
        val stats = controller.getStats("c1")
        assertNotNull(stats)
        stats!!
        assertEquals(100, stats.storageUsedMB)
        assertEquals(200, stats.storageTotalMB)
        assertEquals(10, stats.ramUsedMB)
        assertEquals(20, stats.ramTotalMB)
        assertEquals(30, stats.systemUsedStorageMB)
        assertEquals(40, stats.systemUsedRamMB)

        // The latest update wins for the same container.
        controller.updateStats("c1", 111, 222, 0, 0, 0, 0)
        assertEquals(111, controller.getStats("c1")!!.storageUsedMB)

        // Other containers are untouched.
        assertNull(controller.getStats("c2"))
        controller.updateStats("c2", 1, 2, 3, 4, 5, 6)
        assertEquals(111, controller.getStats("c1")!!.storageUsedMB)
        assertEquals(1, controller.getStats("c2")!!.storageUsedMB)
    }
}
