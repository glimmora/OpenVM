package com.openvm

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.io.path.createTempDirectory

/**
 * PRoot preflight hardening (pure JVM — no Context, no ProcessBuilder):
 *  - [ProotRunner.guestEnvAssignments]: every launch path exports a valid PATH
 *    and never inherits Android host variables into the guest env;
 *  - [ProotRunner.preflightRootfs]: a missing / empty rootfs, or one without a
 *    guest shell, fails BEFORE exec with a message that tells the user what to
 *    do instead of a raw PRoot fatal ("'/bin/sh' not found … $PATH=(null)").
 *
 * The entry-point wiring (throw for setup, null/-1/"" for launch paths, log
 * line with "CRITICAL ERROR") is covered by ProotRunnerRuntimeTest (Robolectric).
 */
class ProotPreflightTest {

    private val tempDirs = mutableListOf<File>()

    private fun newRootfs(name: String): File =
        createTempDirectory(name).toFile().also { tempDirs.add(it) }

    @After
    fun tearDown() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    /** Resolve the `env -i` assignment list the way `env` does: last one wins. */
    private fun resolveEnv(assignments: List<String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (assignment in assignments) {
            assertTrue("assignment must be KEY=VALUE: '$assignment'", assignment.contains('='))
            out[assignment.substringBefore('=')] = assignment.substringAfter('=')
        }
        return out
    }

    private fun assignments(
        extraEnv: Map<String, String> = emptyMap(),
        tawcroot: Boolean = false,
        workingDir: String = "/root",
        hostTmpBind: String? = null
    ): List<String> = ProotRunner.guestEnvAssignments(
        rootFsPath = "/data/user/0/com.openvm/files/rootfs",
        workingDir = workingDir,
        prootBinPath = "/data/app/com.openvm/lib/arm64/libproot.so",
        hostTmpBind = hostTmpBind,
        extraEnv = extraEnv,
        tawcroot = tawcroot
    )

    // ── guest env: PATH is always present ───────────────────────────────────

    @Test
    fun bothEnginesAlwaysExportTheDefaultPath() {
        for (tawcroot in listOf(false, true)) {
            val list = assignments(tawcroot = tawcroot)
            val env = resolveEnv(list)
            assertEquals("PATH (tawcroot=$tawcroot)", ProotRunner.GUEST_DEFAULT_PATH, env["PATH"])
            assertEquals("PATH must be exported exactly once", 1, list.count { it.startsWith("PATH=") })
            assertTrue(env["PATH"]!!.contains("/bin"))
            // The other defaults every guest shell relies on.
            assertEquals("/root", env["HOME"])
            assertEquals("root", env["USER"])
            assertEquals("root", env["LOGNAME"])
            assertEquals("xterm-256color", env["TERM"])
            assertEquals("C.UTF-8", env["LANG"])
            assertEquals("/root", env["PWD"])
            assertEquals("/data/user/0/com.openvm/files/rootfs", env[ProotRunner.ENV_PROOT_ROOTFS])
            assertEquals("/data/app/com.openvm/lib/arm64/libproot.so", env[ProotRunner.ENV_PROOT_BIN])
            assertFalse("TMPDIR is tawcroot-only", env.containsKey("TMPDIR") != tawcroot)
            assertFalse("OPENVM_RUNTIME is tawcroot-only", env.containsKey("OPENVM_RUNTIME") != tawcroot)
        }
    }

    @Test
    fun callerPathOverridesDefaultButBlankPathIsIgnored() {
        val custom = "/usr/local/bin:/usr/bin:/bin:/home/user/.local/bin"
        val overridden = resolveEnv(assignments(mapOf("PATH" to custom)))
        assertEquals(custom, overridden["PATH"])

        // A blank PATH (the "$PATH=(null)" class of bug) must never reach the guest.
        for (blank in listOf("", "   ", "\t")) {
            val list = assignments(mapOf("PATH" to blank), tawcroot = true)
            val env = resolveEnv(list)
            assertEquals("caller PATH '$blank'", ProotRunner.GUEST_DEFAULT_PATH, env["PATH"])
            assertTrue(env["PATH"]!!.isNotBlank())
            assertEquals(1, list.count { it.startsWith("PATH=") })
        }
    }

    @Test
    fun workingDirDrivesHomeAndPwdDefaults() {
        val env = resolveEnv(assignments(workingDir = "/home/alice"))
        assertEquals("/home/alice", env["HOME"])
        assertEquals("/home/alice", env["PWD"])
        val root = resolveEnv(assignments(workingDir = "/"))
        assertEquals("/root", root["HOME"])
        assertEquals("/", root["PWD"])
        val explicit = resolveEnv(
            assignments(mapOf("HOME" to "/home/bob", "USER" to "bob", "PWD" to "/tmp"), workingDir = "/")
        )
        assertEquals("/home/bob", explicit["HOME"])
        assertEquals("bob", explicit["USER"])
        assertEquals("bob", explicit["LOGNAME"])
        assertEquals("/tmp", explicit["PWD"])
    }

    // ── guest env: Android host vars never leak ─────────────────────────────

    @Test
    fun guestEnvOnlyContainsKeysTheRunnerEnumerates() {
        for (tawcroot in listOf(false, true)) {
            val keys = assignments(tawcroot = tawcroot).map { it.substringBefore('=') }
            val allowed = setOf(
                "HOME", "PATH", "USER", "LOGNAME", "TERM", "LANG", "PWD",
                "LC_ALL", "TMPDIR", "OPENVM_RUNTIME",
                ProotRunner.ENV_PROOT_ROOTFS, ProotRunner.ENV_PROOT_BIN, ProotRunner.ENV_HOST_TMP
            )
            assertTrue("unexpected guest keys (tawcroot=$tawcroot): $keys", keys.all { it in allowed })
            val hostVars = keys.filter {
                it.startsWith("ANDROID_") || it in setOf(
                    "LD_LIBRARY_PATH", "LD_PRELOAD", "PROOT_LOADER", "PROOT_TMP_DIR",
                    "EXTERNAL_STORAGE", "BOOTCLASSPATH"
                )
            }
            assertTrue("host vars leaked (tawcroot=$tawcroot): $hostVars", hostVars.isEmpty())
        }
    }

    @Test
    fun hostOnlyKeysForwardedByCallersAreRefused() {
        val env = resolveEnv(
            assignments(
                mapOf(
                    "ANDROID_DATA" to "/data/user/0/com.openvm",
                    "ANDROID_RUNTIME_ROOT" to "/apex/com.android.runtime",
                    "ANDROID_PROPERTY_WORKSPACE" to "28,1",
                    "EXTERNAL_STORAGE" to "/storage/emulated/0",
                    "BOOTCLASSPATH" to "/system/framework/framework.jar",
                    "PROOT_LOADER" to "/data/app/lib/arm64/libprootloader.so",
                    "PROOT_TMP_DIR" to "/data/user/0/com.openvm/cache",
                    "PROROOT_TMP_DIR" to "/stale",
                    "DISPLAY" to ":0"
                )
            )
        )
        for (key in listOf(
            "ANDROID_DATA", "ANDROID_RUNTIME_ROOT", "ANDROID_PROPERTY_WORKSPACE",
            "EXTERNAL_STORAGE", "BOOTCLASSPATH", "PROOT_LOADER", "PROOT_TMP_DIR", "PROROOT_TMP_DIR"
        )) {
            assertFalse("$key must not reach the guest", env.containsKey(key))
        }
        // Legitimate caller vars still pass through.
        assertEquals(":0", env["DISPLAY"])
        assertEquals(ProotRunner.GUEST_DEFAULT_PATH, env["PATH"])
    }

    @Test
    fun libhybrisGuestValuesStayAllowed() {
        // libhybris points LD_LIBRARY_PATH / ANDROID_ROOT at *guest* paths on purpose.
        val env = resolveEnv(
            assignments(
                mapOf(
                    "LD_LIBRARY_PATH" to "/usr/lib/hybris/gl-shims:/usr/lib/hybris",
                    "ANDROID_ROOT" to "/system"
                )
            )
        )
        assertEquals("/usr/lib/hybris/gl-shims:/usr/lib/hybris", env["LD_LIBRARY_PATH"])
        assertEquals("/system", env["ANDROID_ROOT"])
    }

    @Test
    fun malformedNamesAndEmptyValuesAreDropped() {
        val list = assignments(
            mapOf("BAD KEY" to "x", "1ABC" to "y", "A=B" to "z", "EMPTY" to "", "OK" to "1")
        )
        val env = resolveEnv(list)
        assertFalse(env.containsKey("BAD KEY"))
        assertFalse(env.containsKey("1ABC"))
        assertFalse(env.containsKey("A=B"))
        assertFalse(env.containsKey("EMPTY"))
        assertEquals("1", env["OK"])
        // No malformed entry may be parsed as a command by `env`.
        assertTrue(list.all { it.substringBefore('=').matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) })
    }

    @Test
    fun tawcrootPinsRuntimeMarkerAndHostTmpIsExported() {
        val env = resolveEnv(
            assignments(
                extraEnv = mapOf("OPENVM_RUNTIME" to "classic"),
                tawcroot = true,
                hostTmpBind = "/data/user/0/com.openvm/cache/tmp-session"
            )
        )
        assertEquals("tawcroot", env["OPENVM_RUNTIME"])
        assertEquals("/tmp", env["TMPDIR"])
        assertEquals("C.UTF-8", env["LC_ALL"])
        assertEquals("/data/user/0/com.openvm/cache/tmp-session", env[ProotRunner.ENV_HOST_TMP])

        // Classic sessions keep the caller's runtime hint.
        val classic = resolveEnv(assignments(mapOf("OPENVM_RUNTIME" to "classic")))
        assertEquals("classic", classic["OPENVM_RUNTIME"])
        assertFalse(classic.containsKey("TMPDIR"))
        assertFalse(classic.containsKey(ProotRunner.ENV_HOST_TMP))
    }

    @Test
    fun callerIdentityVarsWinWithoutDuplicates() {
        val list = assignments(
            mapOf(
                ProotRunner.ENV_PROOT_ROOTFS to "/other/rootfs",
                ProotRunner.ENV_PROOT_BIN to "/other/libproot.so"
            )
        )
        val env = resolveEnv(list)
        assertEquals("/other/rootfs", env[ProotRunner.ENV_PROOT_ROOTFS])
        assertEquals("/other/libproot.so", env[ProotRunner.ENV_PROOT_BIN])
        assertEquals(1, list.count { it.startsWith("${ProotRunner.ENV_PROOT_ROOTFS}=") })
        assertEquals(1, list.count { it.startsWith("${ProotRunner.ENV_PROOT_BIN}=") })
    }

    // ── preflight decision logic ────────────────────────────────────────────

    private fun failed(result: ProotRunner.Companion.Preflight): ProotRunner.Companion.Preflight.Failed {
        assertTrue("expected a failure, got $result", result is ProotRunner.Companion.Preflight.Failed)
        return result as ProotRunner.Companion.Preflight.Failed
    }

    @Test
    fun missingRootfsDirectoryFailsWithInstallGuidance() {
        val missing = File(newRootfs("openvm-preflight"), "does-not-exist")
        val result = failed(ProotRunner.preflightRootfs(missing.absolutePath))
        assertEquals(ProotRunner.Companion.Preflight.Reason.ROOTFS_MISSING, result.reason)
        assertTrue(result.message.contains(missing.absolutePath))
        assertTrue(result.message.contains("not installed"))
        assertTrue(result.message.contains("Diagnostics"))
        assertTrue(result.message.contains("Repair"))
    }

    @Test
    fun fileInsteadOfRootfsDirectoryFailsAsMissing() {
        val file = File(newRootfs("openvm-preflight"), "rootfs-file").apply { writeText("not a rootfs") }
        val result = failed(ProotRunner.preflightRootfs(file.absolutePath))
        assertEquals(ProotRunner.Companion.Preflight.Reason.ROOTFS_MISSING, result.reason)
    }

    @Test
    fun emptyRootfsDirectoryFailsWithShellGuidance() {
        val empty = newRootfs("openvm-preflight-empty")
        val result = failed(ProotRunner.preflightRootfs(empty.absolutePath))
        assertEquals(ProotRunner.Companion.Preflight.Reason.ROOTFS_EMPTY, result.reason)
        // Same wording contract as the historical check (ProotRunnerRuntimeTest).
        assertTrue(result.message.contains("bin/sh not found at ${File(empty, "bin/sh").absolutePath}"))
        assertTrue(result.message.contains("Rootfs extraction failed"))
        assertTrue(result.message.contains("empty"))
        // …plus what the user should do about it.
        assertTrue(result.message.contains("Diagnostics"))
        assertTrue(result.message.contains("Repair"))
        assertTrue(result.message.contains("reinstall"))
    }

    @Test
    fun rootfsWithFilesButNoShellFailsAsShellMissing() {
        val rootfs = newRootfs("openvm-preflight-noshell").apply {
            File(this, "etc").mkdirs()
            File(this, "etc/os-release").writeText("ID=test\n")
            File(this, "usr/bin").mkdirs()
            File(this, "usr/bin/env").writeBytes(ByteArray(4))
        }
        val result = failed(ProotRunner.preflightRootfs(rootfs.absolutePath))
        assertEquals(ProotRunner.Companion.Preflight.Reason.SHELL_MISSING, result.reason)
        assertTrue(result.message.contains("bin/sh not found"))
        assertTrue(result.message.contains("Rootfs extraction failed"))
        assertFalse(result.message.contains("empty"))
    }

    @Test
    fun rootfsWithShellButWithoutEnvFailsAsEnvMissing() {
        val rootfs = newRootfs("openvm-preflight-noenv").apply {
            File(this, "bin").mkdirs()
            File(this, "bin/sh").writeBytes(ByteArray(4))
        }
        val result = failed(ProotRunner.preflightRootfs(rootfs.absolutePath))
        assertEquals(ProotRunner.Companion.Preflight.Reason.ENV_MISSING, result.reason)
        assertTrue(result.message.contains(ProotRunner.GUEST_ENV_LAUNCHER))
        assertTrue(result.message.contains("reinstall"))
    }

    @Test
    fun completeRootfsPasses() {
        val rootfs = newRootfs("openvm-preflight-ok").apply {
            File(this, "bin").mkdirs()
            File(this, "bin/sh").writeBytes(ByteArray(4))
            File(this, "usr/bin").mkdirs()
            File(this, "usr/bin/env").writeBytes(ByteArray(4))
        }
        assertEquals(ProotRunner.Companion.Preflight.Ok, ProotRunner.preflightRootfs(rootfs.absolutePath))
    }

    @Test
    fun alpineStyleAbsoluteBusyboxSymlinksPass() {
        // Alpine: bin/sh -> /bin/busybox and usr/bin/env -> /bin/busybox are
        // guest-absolute symlinks; host File.exists() is false for those unless
        // the host happens to have /bin/busybox itself.
        val rootfs = newRootfs("openvm-preflight-alpine").apply {
            File(this, "bin").mkdirs()
            File(this, "usr/bin").mkdirs()
            File(this, "bin/busybox").writeBytes(ByteArray(4))
            symlink(File(this, "bin/sh"), "/bin/busybox")
            symlink(File(this, "usr/bin/env"), "/bin/busybox")
        }
        assertEquals(ProotRunner.Companion.Preflight.Ok, ProotRunner.preflightRootfs(rootfs.absolutePath))
        // The host-visible busybox file alone is not enough: sh + env entries are required.
        File(rootfs, "usr/bin/env").delete()
        assertEquals(
            ProotRunner.Companion.Preflight.Reason.ENV_MISSING,
            failed(ProotRunner.preflightRootfs(rootfs.absolutePath)).reason
        )
    }

    @Test
    fun bashOnlyRootfsPasses() {
        val rootfs = newRootfs("openvm-preflight-bash").apply {
            File(this, "usr/bin").mkdirs()
            File(this, "usr/bin/bash").writeBytes(ByteArray(4))
            File(this, "usr/bin/env").writeBytes(ByteArray(4))
        }
        assertEquals(ProotRunner.Companion.Preflight.Ok, ProotRunner.preflightRootfs(rootfs.absolutePath))
    }

    /** Create a symlink; platforms without symlink support fall back to a file. */
    private fun symlink(link: File, target: String) {
        try {
            Files.createSymbolicLink(link.toPath(), File(target).toPath())
        } catch (_: Exception) {
            link.writeBytes(ByteArray(4))
        }
    }
}
