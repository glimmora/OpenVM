package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * ProotMicrobench metric parsing + guest bench script contract:
 *  - every `<KEY>_ms=<number>` line the guest script prints must be parseable,
 *    including PYTHON_SUM_100k (lowercase 'k' — regression: the old
 *    `[A-Z0-9_]+` key charset silently dropped it, so "Python sum" never
 *    appeared in results/charts);
 *  - SKIP markers and log noise must never produce metrics;
 *  - chart rows must reference exactly the keys the bench produces.
 */
class ProotMicrobenchParseTest {

    @Test
    fun parsesPlainAndDecimalMetrics() {
        val metrics = ProotMicrobench.parseMetrics(
            """
            === BENCH_START uname=aarch64 ===
            FORK_TRUE_200_ms=123
            STAT_1500_ms=12.7
              COMPUTE_5000_ms=3
            === BENCH_END ===
            """.trimIndent()
        )
        assertEquals(123.0, metrics["FORK_TRUE_200"]!!, 0.0)
        assertEquals(12.7, metrics["STAT_1500"]!!, 0.0001)
        assertEquals(3.0, metrics["COMPUTE_5000"]!!, 0.0)
        assertEquals(3, metrics.size)
    }

    @Test
    fun parsesPythonSumMetricWithLowercaseK() {
        val metrics = ProotMicrobench.parseMetrics("PYTHON_SUM_100k_ms=42.5\n")
        assertTrue(
            "PYTHON_SUM_100k must parse (lowercase k is part of the key)",
            metrics.containsKey("PYTHON_SUM_100k"),
        )
        assertEquals(42.5, metrics["PYTHON_SUM_100k"]!!, 0.0001)
    }

    @Test
    fun skipMarkerAndNoiseNeverBecomeMetrics() {
        val metrics = ProotMicrobench.parseMetrics(
            """
            PYTHON_SUM_100k_ms=SKIP
            awk: command not found
            proot info: v5.3.0
            99%
            """.trimIndent()
        )
        assertTrue(metrics.isEmpty())
    }

    @Test
    fun laterDuplicateValuesWin() {
        val metrics = ProotMicrobench.parseMetrics("WALL_ms=1\nWALL_ms=9\n")
        assertEquals(9.0, metrics["WALL"]!!, 0.0)
        assertEquals(1, metrics.size)
    }

    /**
     * Script ↔ parser contract: every metric name the guest script emits must
     * be parseable from its own output line shape.
     */
    @Test
    fun everyGuestScriptMetricIsParseable() {
        val root = createTempDirectory("bench-script").toFile()
        try {
            ProotMicrobench.writeGuestScriptForBench(root)
            val script = File(root, "usr/local/bin/openvm-microbench")
            assertTrue(script.isFile)
            assertTrue("bench script must be executable", script.canExecute() || script.setExecutable(true, false))
            val body = script.readText()
            assertTrue(body.startsWith("#!/bin/sh"))

            val emitted = Regex("""([A-Za-z0-9_]+)_ms=""")
                .findAll(body)
                .map { it.groupValues[1] }
                .toSortedSet()
            assertTrue("script must emit several metrics", emitted.size >= 7)
            assertTrue("script must emit the python metric", "PYTHON_SUM_100k" in emitted)

            for (key in emitted) {
                val parsed = ProotMicrobench.parseMetrics("${key}_ms=17.25\n")
                assertEquals(
                    "metric $key emitted by the bench script must be parseable",
                    17.25,
                    parsed[key] ?: -1.0,
                    0.0001,
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun chartRowsMatchGuestScriptMetricsPlusHostMeasurements() {
        val chartKeys = ProotMicrobench.CHART_METRICS.map { it.second }
        assertEquals("chart keys must be unique", chartKeys.size, chartKeys.toSet().size)
        // Host-side measurements not produced by the guest script.
        val hostOnly = setOf("WALL", "COLD")
        val root = createTempDirectory("bench-chart").toFile()
        try {
            ProotMicrobench.writeGuestScriptForBench(root)
            val emitted = Regex("""([A-Za-z0-9_]+)_ms=""")
                .findAll(File(root, "usr/local/bin/openvm-microbench").readText())
                .map { it.groupValues[1] }
                .toSet()
            for (key in chartKeys) {
                if (key in hostOnly) continue
                assertTrue(
                    "chart row $key has no producing bench step",
                    key in emitted,
                )
            }
            for (key in emitted) {
                assertTrue(
                    "bench metric $key has no chart row",
                    key in chartKeys,
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun fmtPublicRoundsLargeValuesAndKeepsOneDecimalBelow100() {
        assertEquals("1234", ProotMicrobench.fmtPublic(1234.0))
        assertEquals("124", ProotMicrobench.fmtPublic(123.6))
        // One decimal below 100 (decimal separator is locale-dependent).
        assertTrue(ProotMicrobench.fmtPublic(42.0).matches(Regex("42[.,]0")))
        assertFalse(ProotMicrobench.fmtPublic(42.0).contains("42.00"))
    }
}
