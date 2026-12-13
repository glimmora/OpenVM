package com.openvm

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Guest `sudo` wrappers for the session-identity feature:
 *  - [buildSudoNoopShimScript] for sudo / root modes (session is fake-root),
 *  - [buildSudoReexecScript] for the restricted-user mode (single-command
 *    fake-root re-exec guarded on the OPENVM_* env vars),
 *  - [installSudoWrapperForUserType] picking the right script per mode.
 */
class SudoWrapperTest {

    private val dollar = '$'

    private fun newEngine(): ContainerRestoreEngine = ContainerRestoreEngine(Application())

    @Test
    fun noopShimPassesTheCommandThroughWithRootGuard() {
        val script = buildSudoNoopShimScript()
        assertTrue("shim needs a shebang", script.startsWith("#!/bin/sh"))
        assertTrue(script.contains("NO_NEW_PRIVS"))
        assertTrue(script.contains("exec \"${dollar}@\""))
        // refuses instead of silently succeeding when the session lost root
        assertTrue(script.contains("id -u"))
        assertTrue(script.contains("sudo: session is not root"))
        // usage line for bare `sudo` with no command
        assertTrue(script.contains("usage: sudo command"))
    }

    @Test
    fun reexecScriptMirrorsProotCommandFlagsInOrder() {
        val script = buildSudoReexecScript()
        // Keep in sync with ProotRunner.prootCommand (classic proot branch):
        // identity first, then -r, the bind set, --sysvipc, /tmp, -w, env -i.
        val flagsInOrder = listOf(
            "--link2symlink",
            "-0",
            "-r \"${dollar}OPENVM_PROOT_ROOTFS\"",
            "-b /dev",
            "-b /dev/urandom:/dev/urandom",
            "-b /dev/null:/dev/null",
            "-b /proc",
            "-b /sys",
            "--sysvipc",
            "-b \"${dollar}OPENVM_HOST_TMP\":/tmp",
            "-w /root",
            "/usr/bin/env -i",
            "HOME=/root",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "TERM=\"${dollar}TERM\"",
            "\"${dollar}@\""
        )
        var previous = -1
        for (needle in flagsInOrder) {
            // search after the previous flag so header comments mentioning a
            // flag (e.g. "proot -0") cannot fake the position
            val index = script.indexOf(needle, previous + 1)
            assertTrue("re-exec script must contain $needle", index >= 0)
            assertTrue(
                "$needle must keep the prootCommand flag order",
                index > previous
            )
            previous = index
        }
    }

    @Test
    fun reexecScriptGuardsOnAllThreeOpenVmEnvVars() {
        val script = buildSudoReexecScript()
        assertTrue(script.contains("-z \"${dollar}OPENVM_PROOT_ROOTFS\""))
        assertTrue(script.contains("-z \"${dollar}OPENVM_PROOT_BIN\""))
        assertTrue(script.contains("-z \"${dollar}OPENVM_HOST_TMP\""))
        // Outside an OpenVM session (missing env) it refuses instead of
        // half-launching a proot with empty paths.
        assertTrue(script.contains("sudo: only available inside an OpenVM session"))
        assertTrue(script.contains("exit 1"))
    }

    @Test
    fun reexecScriptRefusesToRunWithoutTheOpenVmEnv() {
        val dir = createTempDirectory("sudo-reexec-run").toFile()
        val scriptFile = File(dir, "sudo")
        try {
            scriptFile.writeText(buildSudoReexecScript())
            scriptFile.setExecutable(true, false)
            val process = ProcessBuilder("/bin/sh", scriptFile.absolutePath, "true")
                .apply { environment().clear() }
                .start()
            process.waitFor()
            val stderr = process.errorStream.bufferedReader().readText()
            assertEquals("missing env must refuse", 1, process.exitValue())
            assertTrue(
                "refusal must explain the reason",
                stderr.contains("only available inside an OpenVM session")
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun noopShimPrintsUsageAndFailsWithoutACommand() {
        val dir = createTempDirectory("sudo-noop-run").toFile()
        val scriptFile = File(dir, "sudo")
        try {
            scriptFile.writeText(buildSudoNoopShimScript())
            scriptFile.setExecutable(true, false)
            val process = ProcessBuilder("/bin/sh", scriptFile.absolutePath).start()
            process.waitFor()
            val stderr = process.errorStream.bufferedReader().readText()
            assertEquals("bare sudo must fail", 1, process.exitValue())
            assertTrue(stderr.contains("usage: sudo command"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun installWrapperForUserModeWritesTheReexecScript() {
        val rootfs = createTempDirectory("sudo-user").toFile()
        try {
            // real rootfs trees always have /usr/bin — the wrapper replaces
            // the distro sudo there and falls back to a log on failure
            File(rootfs, "usr/bin").mkdirs()
            val logs = mutableListOf<String>()
            newEngine().installSudoWrapperForUserType(
                rootfs,
                ContainerConfig.USER_TYPE_USER,
                onLog = logs::add
            )
            val expected = buildSudoReexecScript()
            val localSudo = File(rootfs, "usr/local/bin/sudo")
            val binSudo = File(rootfs, "usr/bin/sudo")
            assertEquals(expected, localSudo.readText())
            assertEquals(expected, binSudo.readText())
            assertTrue("shim must be executable", localSudo.canExecute())
            assertTrue("shim must be executable", binSudo.canExecute())
            assertTrue(
                "log must mention the restricted-user wrapper",
                logs.any { it.contains("re-exec") }
            )
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun installWrapperForSudoAndRootModesWritesTheNoopShim() {
        for (mode in listOf(ContainerConfig.USER_TYPE_SUDO, ContainerConfig.USER_TYPE_ROOT)) {
            val rootfs = createTempDirectory("sudo-mode-$mode").toFile()
            try {
                File(rootfs, "usr/bin").mkdirs()
                val logs = mutableListOf<String>()
                newEngine().installSudoWrapperForUserType(rootfs, mode, onLog = logs::add)
                val expected = buildSudoNoopShimScript()
                assertEquals(expected, File(rootfs, "usr/local/bin/sudo").readText())
                assertEquals(expected, File(rootfs, "usr/bin/sudo").readText())
                assertTrue(logs.any { it.contains("sudo shim") })
            } finally {
                rootfs.deleteRecursively()
            }
        }
    }

    @Test
    fun installWrapperTreatsUnknownAndNullUserTypesAsSudo() {
        for (mode in listOf("poweruser", null)) {
            val rootfs = createTempDirectory("sudo-unknown").toFile()
            try {
                File(rootfs, "usr/bin").mkdirs()
                newEngine().installSudoWrapperForUserType(rootfs, mode) { }
                assertEquals(
                    buildSudoNoopShimScript(),
                    File(rootfs, "usr/local/bin/sudo").readText()
                )
                assertEquals(
                    buildSudoNoopShimScript(),
                    File(rootfs, "usr/bin/sudo").readText()
                )
            } finally {
                rootfs.deleteRecursively()
            }
        }
    }

    @Test
    fun installWrapperBacksUpTheRealSudoAsSudoReal() {
        val rootfs = createTempDirectory("sudo-backup").toFile()
        try {
            val binDir = File(rootfs, "usr/bin").apply { mkdirs() }
            val realText = "#!/bin/sh\nreal setuid sudo binary\n"
            File(binDir, "sudo").writeText(realText)
            newEngine().installSudoWrapperForUserType(
                rootfs,
                ContainerConfig.USER_TYPE_USER
            ) { }
            // Original binary preserved as sudo.real, replaced by our wrapper.
            assertEquals(realText, File(binDir, "sudo.real").readText())
            assertEquals(buildSudoReexecScript(), File(binDir, "sudo").readText())
            // Re-installing must not back up our own shim over the real binary.
            newEngine().installSudoWrapperForUserType(
                rootfs,
                ContainerConfig.USER_TYPE_USER
            ) { }
            assertEquals(realText, File(binDir, "sudo.real").readText())
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun legacyInstallSudoShimResolvesLegacyRootfsToTheNoopShim() {
        // A rootfs that is not .../containers/<id>/rootfs (legacy single install)
        // has no container entry, so the identity resolves to sudo.
        val rootfs = createTempDirectory("sudo-legacy").toFile()
        try {
            File(rootfs, "usr/bin").mkdirs()
            newEngine().installSudoShim(rootfs) { }
            assertEquals(
                buildSudoNoopShimScript(),
                File(rootfs, "usr/bin/sudo").readText()
            )
            assertFalse(
                "legacy shim must not be the restricted-user re-exec wrapper",
                File(rootfs, "usr/bin/sudo").readText() == buildSudoReexecScript()
            )
        } finally {
            rootfs.deleteRecursively()
        }
    }
}
