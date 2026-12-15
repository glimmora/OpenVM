package com.openvm

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Tests for the OpenVM sudo shim v2 (identity-mode aware emulated sudo):
 *  - [buildSudoShimScript] — wrapper script content (marker + flag contract),
 *  - [ContainerRestoreEngine.installSudoShim] — install, genuine-sudo backup,
 *    idempotent re-runs,
 *  - [ContainerRestoreEngine.removeSudoShims] — restricted-mode cleanup that
 *    restores the genuine sudo from sudo.real,
 *  - [ContainerRestoreEngine.isOurSudoShim] — marker detection.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SudoWrapperTest {

    private fun newEngine(): ContainerRestoreEngine = ContainerRestoreEngine(Application())

    @Test
    fun shimScriptHasShebangMarkerAndFlagContract() {
        val script = buildSudoShimScript()
        assertTrue("shim needs a shebang", script.startsWith("#!/bin/sh"))
        // Marker used by RestoreWrapperMarkers.isOurSudoShim — do not remove it.
        assertTrue(script.contains("OpenVM: sudo shim v2"))
        // -u/--user must be SUPPORTED (the legacy shim silently dropped it).
        assertTrue(script.contains("-u|--user"))
        // Documented no-op flags accepted.
        assertTrue(script.contains("-i|-s|-E|-H|-n|-P|-S"))
        // Unsupported sudo flags rejected with a clear message.
        assertTrue(script.contains("not supported by the OpenVM emulated sudo"))
        // Bare `sudo` prints usage instead of succeeding silently.
        assertTrue(script.contains("usage: sudo [-u user] command"))
    }

    @Test
    fun shimScriptIsValidPosixSh() {
        val dir = createTempDirectory("ovm-sudo")
        val file = dir.resolve("sudo").toFile()
        file.writeText(buildSudoShimScript())
        val rc = ProcessBuilder("sh", "-n", file.absolutePath)
            .redirectErrorStream(true)
            .start()
            .waitFor()
        assertEquals("sh -n must accept the generated shim", 0, rc)
        dir.toFile().deleteRecursively()
    }

    private fun fakeRootfs(): File = createTempDirectory("ovm-rootfs").toFile().apply {
        File(this, "usr/bin").mkdirs()
        File(this, "usr/local/bin").mkdirs()
    }

    @Test
    fun installSudoShimKeepsGenuineSudoAsRealBackup() {
        val rootfs = fakeRootfs()
        File(rootfs, "usr/bin/sudo").writeText("#!/bin/sh\n# genuine setuid sudo (fake)\n")
        newEngine().installSudoShim(rootfs)

        val localSudo = File(rootfs, "usr/local/bin/sudo")
        assertTrue("/usr/local/bin/sudo must be installed", localSudo.isFile)
        assertTrue(localSudo.canExecute())
        assertTrue("shim must be recognized by its marker", newEngine().isOurSudoShim(localSudo))

        val real = File(rootfs, "usr/bin/sudo.real")
        assertTrue("genuine sudo must be kept as sudo.real", real.isFile)
        assertEquals("#!/bin/sh\n# genuine setuid sudo (fake)\n", real.readText())
        assertTrue(
            "/usr/bin/sudo must also be our shim",
            newEngine().isOurSudoShim(File(rootfs, "usr/bin/sudo"))
        )
        rootfs.deleteRecursively()
    }

    @Test
    fun installSudoShimIsIdempotentAcrossRuns() {
        val rootfs = fakeRootfs()
        File(rootfs, "usr/bin/sudo").writeText("#!/bin/sh\n# genuine setuid sudo (fake)\n")
        val engine = newEngine()
        engine.installSudoShim(rootfs)
        // A second run (next session boot) must not wrap our own shim again.
        engine.installSudoShim(rootfs)
        val real = File(rootfs, "usr/bin/sudo.real")
        assertTrue("sudo.real must survive the second run", real.isFile)
        assertFalse(
            "sudo.real must stay the genuine binary, not our shim",
            engine.isOurSudoShim(real)
        )
        rootfs.deleteRecursively()
    }

    @Test
    fun removeSudoShimsRestoresTheGenuineSudo() {
        val rootfs = fakeRootfs()
        File(rootfs, "usr/bin/sudo").writeText("#!/bin/sh\n# genuine setuid sudo (fake)\n")
        val engine = newEngine()
        engine.installSudoShim(rootfs)
        engine.removeSudoShims(rootfs)

        assertFalse(
            "local bin shim must be deleted",
            File(rootfs, "usr/local/bin/sudo").isFile
        )
        val binSudo = File(rootfs, "usr/bin/sudo")
        assertTrue("genuine sudo must be restored at /usr/bin/sudo", binSudo.isFile)
        assertEquals("#!/bin/sh\n# genuine setuid sudo (fake)\n", binSudo.readText())
        assertFalse("sudo.real must be gone after restore", File(rootfs, "usr/bin/sudo.real").exists())
        rootfs.deleteRecursively()
    }
}
