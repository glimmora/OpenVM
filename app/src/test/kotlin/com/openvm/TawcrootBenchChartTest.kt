package com.openvm

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Math behind the Experimental → tawcroot performance check UI: chart bar
 * winners (5% tie band), hybrid routing, recommendations, and report deltas.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TawcrootBenchChartTest {

    private fun ctx(): Context = RuntimeEnvironment.getApplication()

    // Mirrors TawcrootMicrobench.PREFS_TAWCROOT (private in source).
    private fun prefs() = ctx().getSharedPreferences("openvm_tawcroot_microbench", Context.MODE_PRIVATE)

    private fun seedMetrics(json: String) {
        prefs().edit().putString("last_metrics_json", json).commit()
    }

    private fun runResult(
        label: String,
        wall: Double,
        metrics: Map<String, Double>,
        success: Boolean = true
    ) = ProotMicrobench.RunResult(
        runtimeLabel = label,
        success = success,
        wallMs = wall,
        coldStartMs = null,
        metrics = metrics,
        rawTail = "",
        error = null
    )

    private val target = ProotMicrobench.Target("c1", "Debian XFCE", "/data/rootfs")

    // ── Chart bars ──────────────────────────────────────────────────────────

    @Test
    fun chartBarsComputeWinnersAndTies() {
        seedMetrics(
            """
            {"classic":{"WALL":100.0,"FORK_TRUE_200":50.0,"COMPUTE_5000":10.0},
             "tawcroot":{"WALL":80.0,"FORK_TRUE_200":49.0,"COMPUTE_5000":20.0}}
            """.trimIndent()
        )
        val bars = TawcrootMicrobench.loadTawcrootChartBars(ctx())
        // COLD is absent on both sides → filtered out entirely.
        assertEquals(3, bars.size)

        val wall = bars.single { it.key == "WALL" }
        assertEquals("tawcroot", wall.winner)
        assertEquals(100.0, wall.classicMs!!, 0.001)
        assertEquals(80.0, wall.challengerMs!!, 0.001)

        // 1ms difference on a 50ms metric is inside the 5% tie band.
        val fork = bars.single { it.key == "FORK_TRUE_200" }
        assertEquals("tie", fork.winner)

        val compute = bars.single { it.key == "COMPUTE_5000" }
        assertEquals("classic", compute.winner)
    }

    @Test
    fun tieBandBoundaryIsExclusive() {
        // diff == 5% of max → NOT a tie (strictly less-than comparison).
        seedMetrics("""{"classic":{"WALL":100.0},"tawcroot":{"WALL":95.0}}""")
        assertEquals("tawcroot", TawcrootMicrobench.loadTawcrootChartBars(ctx()).single().winner)

        seedMetrics("""{"classic":{"WALL":100.0},"tawcroot":{"WALL":95.1}}""")
        assertEquals("tie", TawcrootMicrobench.loadTawcrootChartBars(ctx()).single().winner)
    }

    @Test
    fun missingChallengerMetricsMarkClassicWinner() {
        seedMetrics("""{"classic":{"WALL":100.0,"STAT_1500":10.0}}""")
        val bars = TawcrootMicrobench.loadTawcrootChartBars(ctx())
        assertEquals(2, bars.size)
        assertTrue(bars.all { it.winner == "classic" && it.challengerMs == null })
    }

    @Test
    fun missingClassicSideYieldsNoBars() {
        seedMetrics("""{"tawcroot":{"WALL":100.0}}""")
        assertTrue(TawcrootMicrobench.loadTawcrootChartBars(ctx()).isEmpty())
        seedMetrics("not json at all")
        assertTrue(TawcrootMicrobench.loadTawcrootChartBars(ctx()).isEmpty())
    }

    // ── Outcome persistence + hybrid routing ────────────────────────────────

    @Test
    fun compareOutcomeDrivesHybridRouting() {
        val classic = runResult(
            "classic proot", 100.0,
            mapOf(
                "FORK_TRUE_200" to 40.0,
                "STAT_1500" to 10.0,
                "WRITE_UNLINK_100" to 8.0,
                "COMPUTE_5000" to 5.0
            )
        )
        val tawc = runResult(
            "tawcroot", 90.0,
            mapOf(
                "FORK_TRUE_200" to 30.0,   // tawcroot wins forks
                "STAT_1500" to 12.0,       // classic wins stat
                "WRITE_UNLINK_100" to 9.0, // classic wins write
                "COMPUTE_5000" to 4.0      // tawcroot wins compute
            )
        )
        TawcrootMicrobench.saveTawcrootCompareOutcome(
            ctx(),
            TawcrootMicrobench.TawcrootCompareReport(target, classic, tawc, true)
        )

        assertTrue(TawcrootMicrobench.hybridUseTawcroot(ctx(), ProotBinary.Purpose.TERMINAL))
        assertTrue(TawcrootMicrobench.hybridUseTawcroot(ctx(), ProotBinary.Purpose.SETUP))
        // Desktop keys: classic wins 2 of 4 desktop metrics.
        assertFalse(TawcrootMicrobench.hybridUseTawcroot(ctx(), ProotBinary.Purpose.DESKTOP))
        assertFalse(TawcrootMicrobench.hybridUseTawcroot(ctx(), ProotBinary.Purpose.GENERAL))

        val summary = TawcrootMicrobench.tawcrootHybridRoutingSummary(ctx())
        assertTrue(summary.contains("terminal/setup → tawcroot"))
        assertTrue(summary.contains("desktop → classic"))
    }

    @Test
    fun hybridRoutingUnsetUntilBenchRuns() {
        assertEquals(
            "Run a tawcroot performance check to configure Hybrid routing.",
            TawcrootMicrobench.tawcrootHybridRoutingSummary(ctx())
        )
        assertFalse(TawcrootMicrobench.hybridUseTawcroot(ctx(), ProotBinary.Purpose.TERMINAL))
        assertFalse(TawcrootMicrobench.hybridUseTawcroot(ctx(), ProotBinary.Purpose.DESKTOP))
    }

    @Test
    fun failedTawcrootKeepsClassicEverywhere() {
        val classic = runResult("classic proot", 100.0, mapOf("FORK_TRUE_200" to 40.0))
        val failed = runResult("tawcroot", 0.0, emptyMap(), success = false)
        TawcrootMicrobench.saveTawcrootCompareOutcome(
            ctx(),
            TawcrootMicrobench.TawcrootCompareReport(target, classic, failed, true)
        )
        assertFalse(TawcrootMicrobench.hybridUseTawcroot(ctx(), ProotBinary.Purpose.TERMINAL))
        assertFalse(TawcrootMicrobench.hybridUseTawcroot(ctx(), ProotBinary.Purpose.DESKTOP))
        val recommendation = TawcrootMicrobench.lastTawcrootRecommendation(ctx())
        assertNotNull(recommendation)
        assertTrue(recommendation!!.contains("Only classic completed"))
    }

    @Test
    fun recommendationTextForBothFailedAndTawcOnly() {
        val failed = runResult("classic proot", 0.0, emptyMap(), success = false)
        val ok = runResult("tawcroot", 50.0, mapOf("FORK_TRUE_200" to 10.0))
        val bothFailed = TawcrootMicrobench.TawcrootCompareReport(target, failed, failed.copy(), true)
        assertEquals("Both failed — stay on classic proot.", TawcrootMicrobench.buildTawcrootRecommendation(bothFailed))

        val tawcOnly = TawcrootMicrobench.TawcrootCompareReport(target, failed, ok, true)
        assertEquals("Only tawcroot completed — use tawcroot always.", TawcrootMicrobench.buildTawcrootRecommendation(tawcOnly))
    }

    // ── Report formatting (percent math shown in the UI) ────────────────────

    @Test
    fun reportFormatShowsNegativeDeltaWhenTawcrootIsFaster() {
        val classic = runResult("classic proot", 100.0, mapOf("FORK_TRUE_200" to 100.0))
        val tawc = runResult("tawcroot", 80.0, mapOf("FORK_TRUE_200" to 60.0))
        val report = TawcrootMicrobench.TawcrootCompareReport(target, classic, tawc, true)
        val text = report.format()
        // wall: (80 - 100) / 100 * 100 = -20.0% (negative = tawcroot faster)
        assertTrue(text.contains("(-20.0%)"))
        assertTrue(text.contains("Delta (tawcroot vs classic; negative = tawcroot faster)"))
        assertTrue(text.contains("Container: Debian XFCE (c1)"))
        assertTrue(text.contains("tawcroot libs present: true"))
    }

    @Test
    fun reportFormatNotesMissingTawcrootLibrary() {
        val classic = runResult("classic proot", 100.0, emptyMap())
        val report = TawcrootMicrobench.TawcrootCompareReport(target, classic, null, false)
        val text = report.format()
        assertTrue(text.contains("tawcroot: libtawcroot.so not packaged (arm64 only)"))
    }

    // ── Report persistence ──────────────────────────────────────────────────

    @Test
    fun lastReportRoundTripAndClear() {
        assertNull(TawcrootMicrobench.loadLastTawcrootReport(ctx()))
        TawcrootMicrobench.saveLastTawcrootReport(ctx(), "report body")
        val loaded = TawcrootMicrobench.loadLastTawcrootReport(ctx())
        assertEquals("report body", loaded!!.first)
        assertTrue(loaded.second > 0L)
        TawcrootMicrobench.clearLastTawcrootReport(ctx())
        assertNull(TawcrootMicrobench.loadLastTawcrootReport(ctx()))
    }
}
