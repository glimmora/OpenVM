package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Storage housekeeping (v1.13.0): pm-family cache-clean commands and the
 * Diagnostics disk-usage helpers.
 */
class StorageHousekeepingTest {

    @Test
    fun everyBinaryPmHasACleanCommand() {
        val pms = listOf("apt", "dnf", "yum", "pacman", "apk", "zypper", "xbps")
        pms.forEach { pm ->
            val cmd = StorageHousekeeping.cleanCacheCommandFor(pm)
            assertNotNull("missing clean command for $pm", cmd)
            assertTrue("$pm command must end in success", cmd!!.trim().endsWith("true"))
        }
    }

    @Test
    fun sourceBasedAndUnknownPmsHaveNoCommand() {
        assertNull(StorageHousekeeping.cleanCacheCommandFor("portage"))
        assertNull(StorageHousekeeping.cleanCacheCommandFor("nix"))
        assertNull(StorageHousekeeping.cleanCacheCommandFor("guix"))
        assertNull(StorageHousekeeping.cleanCacheCommandFor(""))
    }

    @Test
    fun cleanCommandsNeverTouchHomeOrInstalledPackages() {
        // `xbps-remove -O` (clean orphans from the pkg cache) is NOT a package
        // removal — only real uninstall invocations are forbidden here.
        val uninstallPattern = Regex(
            "(apt(-get)? (remove|purge|autoremove))|pacman -R|dnf remove|" +
                "yum remove|apk (del|remove)|zypper (rm|remove)"
        )
        val all = listOf("apt", "dnf", "yum", "pacman", "apk", "zypper", "xbps")
            .mapNotNull { StorageHousekeeping.cleanCacheCommandFor(it) }
        all.forEach { cmd ->
            assertFalse("must not delete user data: $cmd", cmd.contains("/home"))
            assertFalse("must not uninstall packages: $cmd", uninstallPattern.containsMatchIn(cmd))
        }
    }

    @Test
    fun aptCleanTargetsOnlyCachePaths() {
        val cmd = StorageHousekeeping.cleanCacheCommandFor("apt")
        assertTrue(cmd!!.contains("apt-get clean"))
        assertTrue(cmd.contains("/var/lib/apt/lists"))
        assertTrue(cmd.contains("mkdir -p /var/lib/apt/lists/partial"))
    }

    @Test
    fun formatBytesCoversUnits() {
        assertEquals("0 B", StorageHousekeeping.formatBytes(0))
        assertEquals("0 B", StorageHousekeeping.formatBytes(-5))
        assertEquals("512 B", StorageHousekeeping.formatBytes(512))
        assertEquals("4 KB", StorageHousekeeping.formatBytes(4096))
        assertEquals("312 MB", StorageHousekeeping.formatBytes(312L * 1024 * 1024))
        assertEquals("1.4 GB", StorageHousekeeping.formatBytes((1.4 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun dirSizeSumsFilesRecursively() {
        val tmp = createTempDir("ovm-size")
        try {
            File(tmp, "a/rootfs.img").apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(2000))
            File(tmp, "a/b/note.txt").apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(100))
            File(tmp, "top.txt").writeBytes(ByteArray(50))
            assertEquals(2150L, StorageHousekeeping.dirSizeBytes(tmp))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun dirSizeOfMissingPathIsZero() {
        assertEquals(0L, StorageHousekeeping.dirSizeBytes(File("/nonexistent-ovm-path")))
    }

    private fun createTempDir(prefix: String): File =
        kotlin.io.path.createTempDirectory(prefix).toFile()
}

/**
 * Desktop-change safety snapshots (v1.13.0): newest-first ordering, the
 * one-per-container retention rule and the shared byte formatting.
 */
class DesktopSafetyBackupTest {

    @Test
    fun snapshotsSortNewestFirstAndFilterByContainer() {
        val tmp = kotlin.io.path.createTempDirectory("ovm-bkp").toFile()
        try {
            val old = File(tmp, "abc-1000.ovbk").apply { writeText("old") }
            val newer = File(tmp, "abc-2000.ovbk").apply { writeText("new") }
            File(tmp, "other-3000.ovbk").apply { writeText("other container") }
            File(tmp, "abc-notes.txt").apply { writeText("not a snapshot") }
            // Explicit mtimes: files created microseconds apart can share a
            // timestamp on CI runners, which would make the sort ambiguous.
            old.setLastModified(1_000L)
            newer.setLastModified(2_000L)

            val list = DesktopSafetyBackup.snapshotsIn(tmp, "abc")
            assertEquals(listOf("abc-2000.ovbk", "abc-1000.ovbk"), list.map { it.name })
            assertEquals(newer.name, list.first().name)
            assertEquals(old.name, list.last().name)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun pruneKeepsOnlyTheNewestSnapshot() {
        val tmp = kotlin.io.path.createTempDirectory("ovm-prune").toFile()
        try {
            // mtime ordering: c newest, a oldest
            val a = File(tmp, "abc-1000.ovbk").apply { writeText("a") }
            val b = File(tmp, "abc-2000.ovbk").apply { writeText("b") }
            val c = File(tmp, "abc-3000.ovbk").apply { writeText("c") }
            a.setLastModified(1_000L)
            b.setLastModified(2_000L)
            c.setLastModified(3_000L)

            DesktopSafetyBackup.pruneOldSnapshotsIn(tmp, "abc")

            val left = DesktopSafetyBackup.snapshotsIn(tmp, "abc")
            assertEquals(listOf("abc-3000.ovbk"), left.map { it.name })
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun pruneWithOneSnapshotIsANoOp() {
        val tmp = kotlin.io.path.createTempDirectory("ovm-prune1").toFile()
        try {
            val only = File(tmp, "abc-42.ovbk").apply { writeText("only") }
            DesktopSafetyBackup.pruneOldSnapshotsIn(tmp, "abc")
            assertTrue(only.exists())
            assertEquals(1, DesktopSafetyBackup.snapshotsIn(tmp, "abc").size)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun formatBytesDelegatesToSharedFormatter() {
        assertEquals(StorageHousekeeping.formatBytes(2048), DesktopSafetyBackup.formatBytes(2048))
    }
}
