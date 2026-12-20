package com.openvm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * On-disk setup log persistence: survives process death, normalizes rows,
 * rotates at the size cap (last 200 rows into the `.1` sibling), sanitizes
 * the container-id bucket so a hostile id can never escape the logs
 * directory, and clears both files on demand.
 *
 * NOTE: intentionally a single test method — the persistor caches the
 * application context in a static field, so per-method Robolectric
 * applications must not interleave.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SetupLogPersistorTest {

    @Test
    fun appendNormalizesRotatesBoundsAndSanitizesBuckets() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val logsDir = File(context.filesDir, "logs")
        SetupLogPersistor.ensure(context)
        SetupLogPersistor.clear("persist-check")

        // ── Blank input is dropped; multi-line rows are normalized. ──────────
        SetupLogPersistor.append("persist-check", "   ")
        SetupLogPersistor.append("persist-check", "row one\r\n\r\nrow two")
        assertEquals(
            listOf("row one", "row two"),
            SetupLogPersistor.tail("persist-check", 10)
        )

        // ── Size cap: >256KB of appends rotate the tail into the .1 file. ───
        val longLine = "x".repeat(1023) // 1024 bytes + newline per row
        repeat(300) { SetupLogPersistor.append("persist-check", longLine) }

        val active = File(logsDir, "setup-persist-check.log")
        val rotated = File(logsDir, "setup-persist-check.log.1")
        assertTrue("rotation must have produced the .1 tail", rotated.isFile)
        assertEquals(
            "rotated tail keeps the last 200 rows",
            200,
            rotated.readLines().size
        )
        if (active.isFile) {
            assertTrue(
                "active file must stay under the rotation cap (was ${active.length()} bytes)",
                active.length() <= 256L * 1024L + 2L * 1024L
            )
        }
        // Combined readable history is bounded by the requested line count and
        // always ends on the newest row.
        val bounded = SetupLogPersistor.tail("persist-check", 400)
        assertTrue(bounded.size in 1..400)
        assertEquals("tail must end on the most recent row", longLine, bounded.last())
        // Non-positive maxLines returns nothing.
        assertTrue(SetupLogPersistor.tail("persist-check", 0).isEmpty())

        // ── Bucket sanitization: path separators never reach the file name. ─
        SetupLogPersistor.append("../../evil", "payload")
        val sanitized = File(logsDir, "setup-.._.._evil.log")
        assertTrue(
            "container id must be sanitized into the logs dir (found: ${logsDir.list()?.joinToString()})",
            sanitized.isFile
        )
        assertFalse(
            "no file may be created outside the logs dir",
            File(context.filesDir, "evil").exists() || File(context.filesDir.parentFile, "evil").exists()
        )

        // ── Missing / blank container id falls back to the general bucket. ──
        SetupLogPersistor.clear(null)
        SetupLogPersistor.append(null, "general row")
        SetupLogPersistor.append("   ", "blank-bucket row")
        assertEquals(
            listOf("general row", "blank-bucket row"),
            SetupLogPersistor.tail(null, 10)
        )
        assertTrue(File(logsDir, "setup-general.log").isFile)
        SetupLogPersistor.clear(null)
        assertFalse(File(logsDir, "setup-general.log").exists())

        // ── clear() removes active + rotated history for the bucket. ────────
        SetupLogPersistor.clear("persist-check")
        assertFalse(active.exists())
        assertFalse(rotated.exists())
        assertTrue(SetupLogPersistor.tail("persist-check", 10).isEmpty())
    }
}
