package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Pure decision helpers of [BackupRestoreService]: the encrypted-export
 * downgrade guard and the stale temp-archive recovery sweep.
 */
class BackupRestoreServiceGuardsTest {

    @Test
    fun passwordTokenLostIsDetectedOnlyWhenTokenHadPassword() {
        // User asked for encryption but the one-shot store is empty → must fail.
        assertTrue(BackupRestoreService.passwordLostAfterToken("token-1", null))
        // No token → user never wanted a password → plain export is correct.
        assertFalse(BackupRestoreService.passwordLostAfterToken(null, null))
        assertFalse(BackupRestoreService.passwordLostAfterToken(null, "pw"))
        // Token resolved fine.
        assertFalse(BackupRestoreService.passwordLostAfterToken("token-1", "pw"))
        // Blank extra ("" put by an old caller) is equivalent to no token.
        assertFalse(BackupRestoreService.passwordLostAfterToken("", null))
    }

    @Test
    fun staleSweepRemovesOnlyAgedOperationTempFiles() {
        val dir = createTempDirectory("brs-sweep").toFile()
        try {
            val now = System.currentTimeMillis()
            val hourAgo = now - 60L * 60L * 1000L
            val olderThanSweep = now - BackupRestoreService.STALE_TEMP_MAX_AGE_MS - 1000L

            val staleStage = File(dir, "backup_stage_123.tar.gz").apply {
                writeText("stale")
                setLastModified(hourAgo)
            }
            val staleDecrypted = File(dir, "restore_decrypted_456.tar.gz").apply {
                writeText("stale")
                setLastModified(hourAgo)
            }
            val staleRestoreStage = File(dir, "restore_stage_789.tar.gz").apply {
                writeText("stale")
                setLastModified(olderThanSweep)
            }
            val freshStage = File(dir, "backup_stage_999.tar.gz").apply {
                writeText("fresh")
                setLastModified(now)
            }
            // Live hand-off file of the SAF import flow — never swept here.
            val liveHandoff = File(dir, "restore_temp.tar.gz").apply {
                writeText("live")
                setLastModified(hourAgo)
            }
            val unrelated = File(dir, "unrelated_old.bin").apply {
                writeText("x")
                setLastModified(hourAgo)
            }
            val staleDir = File(dir, "backup_stage_dir").apply { mkdirs() }

            val removed = BackupRestoreService.cleanupStaleOperationFiles(dir, now)

            assertEquals(3, removed)
            assertFalse(staleStage.exists())
            assertFalse(staleDecrypted.exists())
            assertFalse(staleRestoreStage.exists())
            assertTrue("fresh staged archive must survive", freshStage.isFile)
            assertTrue("restore_temp hand-off is deleted post-extract, not swept", liveHandoff.isFile)
            assertTrue("foreign files are untouched", unrelated.isFile)
            assertTrue("directories are never deleted by the sweep", staleDir.isDirectory)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun staleSweepToleratesMissingDirectory() {
        val missing = File(createTempDirectory("brs-sweep-none").toFile(), "does-not-exist")
        assertEquals(0, BackupRestoreService.cleanupStaleOperationFiles(missing))
    }

    @Test
    fun staleSweepPrefixListMatchesArchiveTempNames() {
        // Keep in sync with the names the backup/restore flows actually write.
        assertTrue(BackupRestoreService.STALE_TEMP_PREFIXES.contains("backup_stage_"))
        assertTrue(BackupRestoreService.STALE_TEMP_PREFIXES.contains("restore_decrypted_"))
        assertTrue(BackupRestoreService.STALE_TEMP_PREFIXES.contains("restore_stage_"))
    }
}
