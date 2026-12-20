package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * ProotRunner construction + pre-flight semantics that are testable on the JVM:
 *  - init hard-fails when the classic engine binary is missing (REQUIRED engine);
 *  - the guest sudo wrapper always gets the CLASSIC proot CLI path, even for
 *    tawcroot sessions ([ProotRunner.guestIdentityProotBinPath]);
 *  - every session entry point refuses a rootfs without a guest shell
 *    (throws for setup, returns null/-1 for launch paths).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ProotRunnerRuntimeTest {

    private lateinit var ctx: android.content.Context
    private lateinit var nativeDir: File
    private lateinit var logs: MutableList<String>

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear().commit()
        nativeDir = File(ctx.filesDir, "runner-native").apply {
            deleteRecursively()
            mkdirs()
        }
        ctx.applicationInfo.nativeLibraryDir = nativeDir.absolutePath
        logs = mutableListOf()
    }

    private fun stageClassicEngine() {
        File(nativeDir, "libproot.so").writeBytes(ByteArray(16) { it.toByte() })
        File(nativeDir, "libprootloader.so").writeBytes(ByteArray(16) { it.toByte() })
    }

    private fun newRunner(purpose: ProotBinary.Purpose = ProotBinary.Purpose.GENERAL): ProotRunner =
        ProotRunner(ctx, { logs.add(it) }, purpose)

    private fun emptyRootfs(name: String): File =
        File(ctx.filesDir, name).apply {
            deleteRecursively()
            mkdirs()
        }

    @Test
    fun initFailsFastWhenClassicEngineMissing() {
        try {
            newRunner()
            fail("expected IllegalStateException when libproot.so is missing")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("rootless runtime not found"))
            assertTrue(logs.any { it.contains("FATAL") && it.contains("libproot.so") })
        }
    }

    @Test
    fun initSucceedsWithStagedClassicEngine() {
        stageClassicEngine()
        val runner = newRunner(ProotBinary.Purpose.SETUP)
        assertEquals(
            File(nativeDir, "libproot.so").absolutePath,
            runner.guestIdentityProotBinPath,
        )
    }

    @Test
    fun tawcrootSessionStillAdvertisesClassicProotForSudoWrapper() {
        stageClassicEngine()
        File(nativeDir, "libtawcroot.so").writeBytes(ByteArray(16) { it.toByte() })
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).edit()
            .putString(ProotBinary.PREF_RUNTIME_MODE, "tawcroot")
            .commit()
        val runner = newRunner(ProotBinary.Purpose.DESKTOP)
        assertTrue(logs.any { it.contains("tawcroot") })
        // The guest wrapper speaks the classic proot CLI: it must never receive
        // the systrap runtime path (no -r/-b of its own dialect).
        assertEquals(
            File(nativeDir, "libproot.so").absolutePath,
            runner.guestIdentityProotBinPath,
        )
    }

    @Test
    fun executeSetupScriptThrowsWhenRootfsHasNoShell() {
        stageClassicEngine()
        val runner = newRunner(ProotBinary.Purpose.SETUP)
        val rootfs = emptyRootfs("no-shell-setup")
        try {
            runner.executeSetupScript(rootfs.absolutePath, "/root/install.sh")
            fail("expected IllegalStateException for rootfs without bin/sh")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("bin/sh not found"))
            assertTrue(e.message!!.contains("Rootfs extraction failed"))
            assertTrue(logs.any { it.contains("CRITICAL ERROR") })
        }
    }

    @Test
    fun launchPathsReturnNullInsteadOfThrowingWhenRootfsHasNoShell() {
        stageClassicEngine()
        val runner = newRunner(ProotBinary.Purpose.DESKTOP)
        val rootfs = emptyRootfs("no-shell-launch")
        assertNull(runner.launchPersistent(rootfs.absolutePath, "/root/launch.sh", "/tmp"))
        assertNull(runner.launchAsync(rootfs.absolutePath, "/root/launch.sh", "/tmp") { })
        runner.executeLaunchScript(rootfs.absolutePath, "/root/launch.sh", "/tmp")
        assertTrue(logs.any { it.contains("bin/sh not found") })
        assertEquals(-1, runner.executeCommand(rootfs.absolutePath, "true"))
    }

    @Test
    fun destroyActiveProcessIsSafeWithoutActiveSession() {
        stageClassicEngine()
        val runner = newRunner()
        runner.destroyActiveProcess() // must not throw
        assertNull(runner.activeProcess)
    }
}
