package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Per-container status contract of [ContainerCardController]: which card reads
 * as running, and how terminate / install-abort clear that state. Guards against
 * the historical bug where the "Running" badge and Stop button stuck to the
 * first card regardless of which container was actually live.
 */
class ContainerCardControllerStatusTest {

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
    fun freshControllerHasNoActiveSession() {
        val controller = newController()
        assertNull(controller.getActiveContainerId())
        assertFalse(controller.isGuiSessionActive())
        assertFalse(controller.isShellSessionActive())
        assertFalse(controller.isSessionActiveFor("c1"))
    }

    @Test
    fun onlyTheTrulyActiveContainerReadsAsRunning() {
        val controller = newController()

        // Second card in the list launches a terminal: only that id is live.
        controller.setActiveContainer("c2", guiActive = false, shellActive = true)
        assertEquals("c2", controller.getActiveContainerId())
        assertTrue(controller.isSessionActiveFor("c2"))
        assertFalse("first card must not inherit the running state", controller.isSessionActiveFor("c1"))

        // Switching the live session to another card moves the badge with it.
        controller.setActiveContainer("c1", guiActive = true, shellActive = false)
        assertTrue(controller.isSessionActiveFor("c1"))
        assertFalse(controller.isSessionActiveFor("c2"))
        assertTrue(controller.isGuiSessionActive())
        assertFalse(controller.isShellSessionActive())
    }

    @Test
    fun terminateClearsTheActiveState() {
        val controller = newController()
        controller.setActiveContainer("c1", guiActive = true, shellActive = true)
        assertTrue(controller.isSessionActiveFor("c1"))

        // Same call terminateSession() makes on the adapter.
        controller.setActiveContainer(null, guiActive = false, shellActive = false)
        assertNull(controller.getActiveContainerId())
        assertFalse(controller.isGuiSessionActive())
        assertFalse(controller.isShellSessionActive())
        assertFalse("no card may show running after terminate", controller.isSessionActiveFor("c1"))
    }

    @Test
    fun nullIdNeverKeepsStaleSessionFlags() {
        val controller = newController()
        controller.setActiveContainer("c1", guiActive = true, shellActive = true)

        // Defensive: even a caller passing live flags with a null id (e.g. the
        // updateAdapterActiveState idle branch) must not leave flags behind.
        controller.setActiveContainer(null, guiActive = true, shellActive = true)
        assertNull(controller.getActiveContainerId())
        assertFalse(controller.isGuiSessionActive())
        assertFalse(controller.isShellSessionActive())
    }

    @Test
    fun rapidSuccessiveLaunchesNeverLeaveAStaleActiveId() {
        val controller = newController()

        // Rapid back-to-back launches of two different containers.
        repeat(3) {
            controller.setActiveContainer("c1", shellActive = true)
            controller.setActiveContainer("c2", guiActive = true)
        }

        // Last launch wins; the earlier card is never stuck as running.
        assertEquals("c2", controller.getActiveContainerId())
        assertTrue(controller.isSessionActiveFor("c2"))
        assertFalse(controller.isSessionActiveFor("c1"))
    }

    @Test
    fun abortInstallClearsTheInstallingContainer() {
        val controller = newController()
        controller.setInstallingContainer("c1")
        controller.updateInstallProgress("Downloading rootfs", 60)
        assertEquals("c1", controller.getInstallingContainerId())

        // Same call abortInstallation() makes on the adapter.
        controller.setInstallingContainer(null)
        assertNull(controller.getInstallingContainerId())
        assertEquals("", controller.getInstallProgressMessage())
        assertEquals(-1, controller.getInstallProgressPercent())
    }

    @Test
    fun installingStateIsScopedPerContainerId() {
        val controller = newController()

        controller.setInstallingContainer("c1")
        assertEquals("only c1 is installing", "c1", controller.getInstallingContainerId())
        assertNotEquals("c2 is not installing", "c2", controller.getInstallingContainerId())

        // Moving the install to another container replaces the id — the state is
        // never a global "some card is installing" flag.
        controller.updateInstallProgress("Unpacking", 40)
        controller.setInstallingContainer("c2")
        assertEquals("c2", controller.getInstallingContainerId())
        assertEquals("progress resets for the new container", "Preparing...", controller.getInstallProgressMessage())
        assertEquals(-1, controller.getInstallProgressPercent())
    }

    @Test
    fun installingAnotherContainerDoesNotDisturbTheActiveSession() {
        val controller = newController()
        controller.setActiveContainer("c1", shellActive = true)

        controller.setInstallingContainer("c2")
        assertTrue("c1 keeps its live session", controller.isSessionActiveFor("c1"))
        assertEquals("c2", controller.getInstallingContainerId())
        assertFalse(controller.isSessionActiveFor("c2"))
    }
}
