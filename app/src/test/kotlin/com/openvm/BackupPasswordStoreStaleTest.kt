package com.openvm

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * One-shot password store: stale-file sweep for hand-offs that died before the
 * service consumed them. The password itself is never persisted long-term.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BackupPasswordStoreStaleTest {

    private lateinit var context: android.content.Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        BackupPasswordStore.clear(context)
    }

    @Test
    fun clearStaleRemovesAgedPasswordFile() {
        val token = BackupPasswordStore.put(context, "stale-secret")
        val file = File(File(context.noBackupFilesDir, "backup_pw"), token)
        assertTrue(file.isFile)
        file.setLastModified(System.currentTimeMillis() - 60L * 60L * 1000L)

        assertEquals(1, BackupPasswordStore.clearStale(context))
        assertFalse(file.exists())
        // The password is gone for good — no second take.
        assertNull(BackupPasswordStore.take(context, token))
    }

    @Test
    fun clearStaleKeepsFreshPasswordForInFlightExport() {
        // put() happens immediately before startForegroundService(); the sweep
        // runs in the service's onCreate and must never eat this file.
        val token = BackupPasswordStore.put(context, "fresh-secret")
        assertEquals(0, BackupPasswordStore.clearStale(context))
        assertEquals("fresh-secret", BackupPasswordStore.take(context, token))
    }

    @Test
    fun clearStaleOnEmptyStoreIsZero() {
        assertEquals(0, BackupPasswordStore.clearStale(context))
    }
}
