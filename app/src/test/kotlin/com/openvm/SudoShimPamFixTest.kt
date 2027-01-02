package com.openvm

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Fix for the user-reported Debian bug:
 *
 *   sudo apt-get update → Password: → su: System error
 *
 * The sudo shim elevates sudoer sessions via `su root -c`; util-linux su
 * authenticates through PAM, and the stock pam_unix module falls back to the
 * setuid /sbin/unix_chkpwd helper — which can never run under PRoot (Android
 * NO_NEW_PRIVS), so PAM returned PAM_SYSTEM_ERR ("System error") for every
 * password and sudo was completely broken in sudoer mode.
 *
 * Covered here (plain JUnit4 + temp dirs, BootstrapDownloadOpsResumeTest
 * style — the PAM helpers take a rootfs File and never need Android Context):
 *  - [buildSuPamConf] — permissive stack content + OpenVM marker,
 *  - [ensurePermissiveSuPam] — install path: preserves the distro original
 *    once, idempotent re-runs, skips non-PAM guests (Alpine busybox su)
 *    silently without creating /etc/pam.d,
 *  - [restoreSuPam] — restricted mode: restores the original from
 *    su.openvm-orig, removes our file when no backup exists, and leaves
 *    distro files we never touched alone.
 */
class SudoShimPamFixTest {

    private var dir: File? = null
    private var counter = 0

    @Before
    fun setUp() {
        dir = createTempDirectory("openvm-su-pam").toFile()
    }

    @After
    fun tearDown() {
        dir?.deleteRecursively()
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /** Fresh unique rootfs skeleton (no /etc/pam.d, no su binary). */
    private fun rootfs(): File = File(dir, "rootfs-${counter++}").apply { mkdirs() }

    private fun pamDir(rootfs: File): File = File(rootfs, "etc/pam.d")

    private fun suPam(rootfs: File): File = File(rootfs, "etc/pam.d/su")

    private fun backup(rootfs: File): File = File(rootfs, "etc/pam.d/$SU_PAM_BACKUP")

    /** Stand-in for a stock Debian /etc/pam.d/su (would fail under PRoot). */
    private val distroSuPam = """
        #%PAM-1.0
        auth       required   pam_unix.so
        account    required   pam_unix.so
        session    required   pam_limits.so
        """.trimIndent() + "\n"

    // ── buildSuPamConf ───────────────────────────────────────────────────────

    @Test
    fun suPamConfHasHeaderMarkerAndPermissiveStack() {
        val conf = buildSuPamConf()
        assertTrue("must start with the PAM header", conf.startsWith("#%PAM-1.0"))
        // Marker used by isOurSuPam for idempotence + restore detection.
        assertTrue("must carry the OpenVM marker", conf.contains(SU_PAM_MARKER))
        // pam_rootok: root→user su (already emulated root) succeeds directly.
        assertTrue(conf.contains("pam_rootok.so"))
        // pam_permit: sudoer (uid 1000) su without unix_chkpwd.
        assertTrue(conf.contains("pam_permit.so"))
        // The stack must never call pam_unix (unix_chkpwd cannot run in PRoot).
        assertFalse(conf.contains("pam_unix"))
    }

    // ── ensurePermissiveSuPam: install path ──────────────────────────────────

    @Test
    fun ensurePreservesDistroOriginalOnceAndWritesOurs() {
        val rootfs = rootfs().apply { pamDir(this).mkdirs() }
        suPam(rootfs).writeText(distroSuPam)
        // A sibling PAM file must survive untouched.
        val other = File(pamDir(rootfs), "other").apply { writeText("pam_deny\n") }

        val logs = mutableListOf<String>()
        ensurePermissiveSuPam(rootfs) { logs.add(it) }

        assertEquals(
            "our permissive stack must replace the distro's",
            buildSuPamConf(),
            suPam(rootfs).readText()
        )
        assertEquals(
            "the distro original must be preserved as su.openvm-orig",
            distroSuPam,
            backup(rootfs).readText()
        )
        assertEquals("sibling PAM files must be untouched", "pam_deny\n", other.readText())
        assertTrue("install must log a ✓ line", logs.any { it.startsWith("✓") })
    }

    @Test
    fun ensureIsIdempotentOnSecondRun() {
        val rootfs = rootfs().apply { pamDir(this).mkdirs() }
        suPam(rootfs).writeText(distroSuPam)
        ensurePermissiveSuPam(rootfs)
        val capturedBackup = backup(rootfs).readText()

        // Second run (next session start): must be a complete no-op.
        val logs = mutableListOf<String>()
        ensurePermissiveSuPam(rootfs) { logs.add(it) }
        assertEquals(buildSuPamConf(), suPam(rootfs).readText())
        assertEquals("backup must not be churned", capturedBackup, backup(rootfs).readText())
        assertTrue("second run must not log anything", logs.isEmpty())

        // A file that already carries our marker (even a locally tweaked one)
        // must not be rewritten — proving the run performed no write at all.
        val sentinel = buildSuPamConf() + "# local sentinel\n"
        suPam(rootfs).writeText(sentinel)
        ensurePermissiveSuPam(rootfs) { logs.add(it) }
        assertEquals("our-marker files must be left untouched", sentinel, suPam(rootfs).readText())
        assertTrue("marker files must not be logged as installed", logs.isEmpty())

        // No backup may be (re)created once the current file is ours: the
        // original is preserved only when the file being replaced is not ours.
        backup(rootfs).delete()
        ensurePermissiveSuPam(rootfs) { logs.add(it) }
        assertFalse("backup must not be recreated for our own file", backup(rootfs).exists())
        assertEquals("our file must stay as-is", sentinel, suPam(rootfs).readText())
    }

    @Test
    fun ensureSkipsNonPamGuestsSilently() {
        // No /etc/pam.d and no su binary at all.
        run {
            val rootfs = rootfs()
            val logs = mutableListOf<String>()
            ensurePermissiveSuPam(rootfs) { logs.add(it) }
            assertFalse(
                "must not create /etc/pam.d on guests without PAM",
                File(rootfs, "etc/pam.d").exists()
            )
            assertTrue("non-PAM guests are skipped silently", logs.isEmpty())
        }
        // Alpine shape: busybox su (no PAM, authenticates against /etc/shadow).
        run {
            val rootfs = rootfs().apply { File(this, "usr/bin").mkdirs() }
            File(rootfs, "usr/bin/su").writeText("busybox v1.36 multi-call binary")
            val logs = mutableListOf<String>()
            ensurePermissiveSuPam(rootfs) { logs.add(it) }
            assertFalse(
                "busybox su does not use PAM — /etc/pam.d must not be created",
                File(rootfs, "etc/pam.d").exists()
            )
            assertTrue(logs.isEmpty())
        }
    }

    @Test
    fun ensureCreatesPamDirWhenSuIsUtilLinuxWithoutPamD() {
        // PAM guest whose /etc/pam.d is missing (util-linux su present): the
        // dir is created and our stack installed, with no original to back up.
        val rootfs = rootfs().apply { File(this, "usr/bin").mkdirs() }
        File(rootfs, "usr/bin/su").writeText("\u007fELF fake su from util-linux 2.38.1")

        ensurePermissiveSuPam(rootfs)

        assertTrue(
            "util-linux su implies PAM — /etc/pam.d must be created",
            pamDir(rootfs).isDirectory
        )
        assertEquals(buildSuPamConf(), suPam(rootfs).readText())
        assertFalse("no distro original existed, none must be backed up", backup(rootfs).exists())
    }

    @Test
    fun ensureHandlesPamDWithoutExistingSuServiceFile() {
        // PAM distro that ships no /etc/pam.d/su (su would hit /etc/pam.d/other
        // and fail) — we install ours, nothing to preserve.
        val rootfs = rootfs().apply { pamDir(this).mkdirs() }
        ensurePermissiveSuPam(rootfs)
        assertEquals(buildSuPamConf(), suPam(rootfs).readText())
        assertFalse(backup(rootfs).exists())
    }

    // ── suBinaryIsUtilLinux detection ────────────────────────────────────────

    @Test
    fun suBinaryDetectionDistinguishesUtilLinuxFromBusybox() {
        val utilLinux = rootfs().apply { File(this, "usr/bin").mkdirs() }
        File(utilLinux, "usr/bin/su").writeText("\u007fELF su from util-linux 2.38.1")
        assertTrue("util-linux banner must be detected", suBinaryIsUtilLinux(utilLinux))

        val busybox = rootfs().apply { File(this, "usr/bin").mkdirs() }
        File(busybox, "usr/bin/su").writeText("busybox multi-call binary")
        assertFalse("busybox su must not be detected", suBinaryIsUtilLinux(busybox))

        // Pre-usrmerge layout: su only at /bin/su.
        val mergedUsr = rootfs().apply { File(this, "bin").mkdirs() }
        File(mergedUsr, "bin/su").writeText("\u007fELF su from util-linux 2.39")
        assertTrue("/bin/su fallback must be detected", suBinaryIsUtilLinux(mergedUsr))

        assertFalse("no su binary → not util-linux", suBinaryIsUtilLinux(rootfs()))
    }

    // ── restoreSuPam: restricted mode ────────────────────────────────────────

    @Test
    fun restorePutsTheDistroOriginalBack() {
        val rootfs = rootfs().apply { pamDir(this).mkdirs() }
        suPam(rootfs).writeText(distroSuPam)
        ensurePermissiveSuPam(rootfs)

        val logs = mutableListOf<String>()
        restoreSuPam(rootfs) { logs.add(it) }

        assertEquals(
            "restricted mode must restore the distro stack",
            distroSuPam,
            suPam(rootfs).readText()
        )
        assertFalse("backup must be consumed", backup(rootfs).exists())
        assertTrue(logs.any { it.startsWith("✓") })
    }

    @Test
    fun restoreRemovesOurFileWhenNoBackupExists() {
        // Guest had no /etc/pam.d/su before us → nothing to restore, so our
        // file must simply be gone (no permissive PAM left behind).
        val rootfs = rootfs().apply { pamDir(this).mkdirs() }
        ensurePermissiveSuPam(rootfs)
        assertFalse(backup(rootfs).exists())

        restoreSuPam(rootfs)

        assertFalse("our permissive stack must be removed", suPam(rootfs).exists())
        assertFalse(backup(rootfs).exists())
        assertTrue("the /etc/pam.d dir itself may stay", pamDir(rootfs).isDirectory)
    }

    @Test
    fun restoreLeavesDistroFilesWeNeverTouchedAlone() {
        // Restricted mode on a guest where we never installed anything: the
        // distro's own /etc/pam.d/su must survive untouched.
        val rootfs = rootfs().apply { pamDir(this).mkdirs() }
        suPam(rootfs).writeText(distroSuPam)

        val logs = mutableListOf<String>()
        restoreSuPam(rootfs) { logs.add(it) }

        assertEquals("untouched distro stack must survive", distroSuPam, suPam(rootfs).readText())
        assertTrue(logs.isEmpty())
    }

    @Test
    fun restoreIsSilentNoOpWithoutPamD() {
        val rootfs = rootfs()
        val logs = mutableListOf<String>()
        restoreSuPam(rootfs) { logs.add(it) }
        assertFalse(File(rootfs, "etc/pam.d").exists())
        assertTrue(logs.isEmpty())
    }
}
