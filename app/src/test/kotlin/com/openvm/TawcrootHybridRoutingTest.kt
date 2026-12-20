package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * tawcroot hybrid routing ([TawcrootMicrobench]):
 *  - without a completed (tawcroot-side OK) check, hybrid never routes to tawcroot;
 *  - terminal/setup follow the fork winner, desktop/general the file-metric winner;
 *  - compare outcomes persist and reload as chart bars / summary / recommendation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TawcrootHybridRoutingTest {

    private val ctx get() = RuntimeEnvironment.getApplication()

    @Before
    fun cleanPrefs() {
        TawcrootMicrobench.clearLastTawcrootReport(ctx)
    }

    private fun classicRun(
        success: Boolean = true,
        wallMs: Double = 1000.0,
        metrics: Map<String, Double> = mapOf(
            "FORK_TRUE_200" to 200.0,
            "FORK_SH_100" to 150.0,
            "STAT_1500" to 90.0,
            "WRITE_UNLINK_100" to 60.0,
            "COMPUTE_5000" to 5.0,
        )
    ) = ProotMicrobench.RunResult(
        runtimeLabel = "classic proot",
        success = success,
        wallMs = wallMs,
        coldStartMs = 250.0,
        metrics = if (success) metrics else emptyMap(),
        rawTail = "",
        error = if (success) null else "exit=1",
        useTawcroot = false
    )

    private fun tawcRun(
        success: Boolean = true,
        wallMs: Double = 900.0,
        metrics: Map<String, Double> = mapOf(
            "FORK_TRUE_200" to 100.0,
            "FORK_SH_100" to 80.0,
            "STAT_1500" to 95.0,
            "WRITE_UNLINK_100" to 55.0,
            "COMPUTE_5000" to 6.0,
        )
    ) = ProotMicrobench.RunResult(
        runtimeLabel = "tawcroot",
        success = success,
        wallMs = wallMs,
        coldStartMs = 120.0,
        metrics = if (success) metrics else emptyMap(),
        rawTail = "",
        error = if (success) null else "Timed out after 90s",
        useTawcroot = true
    )

    private fun report(
        classic: ProotMicrobench.RunResult,
        tawc: ProotMicrobench.RunResult?
    ) = TawcrootMicrobench.TawcrootCompareReport(
        target = ProotMicrobench.Target("c1", "Debian XFCE", "/data/rootfs"),
        classic = classic,
        tawcroot = tawc,
        tawcrootAvailable = tawc != null
    )

    @Test
    fun hybridNeverUsesTawcrootBeforeACheckRan() {
        for (purpose in ProotBinary.Purpose.entries) {
            assertFalse("purpose $purpose", TawcrootMicrobench.hybridUseTawcroot(ctx, purpose))
        }
        assertTrue(
            TawcrootMicrobench.tawcrootHybridRoutingSummary(ctx)
                .contains("Run a tawcroot performance check")
        )
        assertNull(TawcrootMicrobench.loadLastTawcrootReport(ctx))
        assertNull(TawcrootMicrobench.lastTawcrootRecommendation(ctx))
    }

    @Test
    fun hybridStaysClassicWhenOnlyClassicPassed() {
        TawcrootMicrobench.saveTawcrootCompareOutcome(ctx, report(classicRun(), null))
        for (purpose in ProotBinary.Purpose.entries) {
            assertFalse("purpose $purpose", TawcrootMicrobench.hybridUseTawcroot(ctx, purpose))
        }
    }

    @Test
    fun hybridUsesTawcrootWhenOnlyTawcrootPassed() {
        // Classic broken + tawcroot healthy: winners degrade to the wall winner
        // ("Only tawcroot completed — use tawcroot always").
        TawcrootMicrobench.saveTawcrootCompareOutcome(ctx, report(classicRun(success = false), tawcRun()))
        for (purpose in ProotBinary.Purpose.entries) {
            assertTrue("purpose $purpose", TawcrootMicrobench.hybridUseTawcroot(ctx, purpose))
        }
    }

    @Test
    fun hybridRoutesTerminalByForkWinnerAndDesktopByFileMetrics() {
        // tawcroot wins forks (100 < 200) and wall; classic wins STAT (90 < 95).
        TawcrootMicrobench.saveTawcrootCompareOutcome(ctx, report(classicRun(), tawcRun()))
        assertTrue(TawcrootMicrobench.hybridUseTawcroot(ctx, ProotBinary.Purpose.TERMINAL))
        assertTrue(TawcrootMicrobench.hybridUseTawcroot(ctx, ProotBinary.Purpose.SETUP))
        // Desktop winner: STAT/WRITE/COMPUTE/READ counts — classic wins STAT+COMPUTE
        // vs tawcroot WRITE → 2:1 for classic → desktop stays classic.
        assertFalse(TawcrootMicrobench.hybridUseTawcroot(ctx, ProotBinary.Purpose.DESKTOP))
        assertFalse(TawcrootMicrobench.hybridUseTawcroot(ctx, ProotBinary.Purpose.GENERAL))

        val summary = TawcrootMicrobench.tawcrootHybridRoutingSummary(ctx)
        assertTrue(summary.contains("terminal/setup → tawcroot"))
        assertTrue(summary.contains("desktop → classic"))
    }

    @Test
    fun hybridRoutesDesktopToTawcrootWhenItWinsFileMetrics() {
        val tawc = tawcRun(
            metrics = mapOf(
                "FORK_TRUE_200" to 300.0, // forks lose
                "FORK_SH_100" to 250.0,
                "STAT_1500" to 50.0,     // file work wins 4:0
                "WRITE_UNLINK_100" to 40.0,
                "COMPUTE_5000" to 3.0,
                "READ_OSRELEASE_100" to 10.0,
            )
        )
        TawcrootMicrobench.saveTawcrootCompareOutcome(ctx, report(classicRun(), tawc))
        assertFalse(TawcrootMicrobench.hybridUseTawcroot(ctx, ProotBinary.Purpose.TERMINAL))
        assertTrue(TawcrootMicrobench.hybridUseTawcroot(ctx, ProotBinary.Purpose.DESKTOP))
        assertTrue(TawcrootMicrobench.hybridUseTawcroot(ctx, ProotBinary.Purpose.GENERAL))
    }

    @Test
    fun compareOutcomePersistsChartBarsAndRecommendation() {
        TawcrootMicrobench.saveTawcrootCompareOutcome(ctx, report(classicRun(), tawcRun()))
        val bars = TawcrootMicrobench.loadTawcrootChartBars(ctx)
        assertTrue(bars.isNotEmpty())

        val forks = bars.first { it.key == "FORK_TRUE_200" }
        assertEquals("tawcroot", forks.winner)
        assertEquals(200.0, forks.classicMs!!, 0.0)
        assertEquals(100.0, forks.challengerMs!!, 0.0)

        val stat = bars.first { it.key == "STAT_1500" }
        assertEquals("classic", stat.winner)

        // A clear wall-time winner is reported (900 ms vs 1000 ms).
        val wall = bars.first { it.key == "WALL" }
        assertEquals("tawcroot", wall.winner)

        val rec = TawcrootMicrobench.lastTawcrootRecommendation(ctx)
        assertNotNull(rec)
        assertTrue(rec!!.contains("Hybrid would use"))
    }

    @Test
    fun chartBarsTolerateMissingChallengerSide() {
        val classic = classicRun()
        TawcrootMicrobench.saveTawcrootCompareOutcome(ctx, report(classic, null))
        val bars = TawcrootMicrobench.loadTawcrootChartBars(ctx)
        assertTrue(bars.isNotEmpty())
        assertTrue(bars.all { it.challengerMs == null })
        assertTrue(bars.all { it.winner == "classic" })
    }

    @Test
    fun failedRunsProduceNoChartBars() {
        val classic = classicRun(success = false)
        TawcrootMicrobench.saveTawcrootCompareOutcome(ctx, report(classic, tawcRun(success = false)))
        assertTrue(TawcrootMicrobench.loadTawcrootChartBars(ctx).isEmpty())
    }

    @Test
    fun corruptedMetricsJsonYieldsEmptyChart() {
        ctx.getSharedPreferences("openvm_tawcroot_microbench", android.content.Context.MODE_PRIVATE)
            .edit().putString("last_metrics_json", "not json").commit()
        assertTrue(TawcrootMicrobench.loadTawcrootChartBars(ctx).isEmpty())
    }

    @Test
    fun recommendationCoversAllOutcomeCombinations() {
        assertEquals(
            "Both failed — stay on classic proot.",
            TawcrootMicrobench.buildTawcrootRecommendation(
                report(classicRun(success = false), tawcRun(success = false))
            )
        )
        assertEquals(
            "Only tawcroot completed — use tawcroot always.",
            TawcrootMicrobench.buildTawcrootRecommendation(
                report(classicRun(success = false), tawcRun())
            )
        )
        assertEquals(
            "Only classic completed — Hybrid will keep classic until tawcroot passes.",
            TawcrootMicrobench.buildTawcrootRecommendation(report(classicRun(), null))
        )
        val both = TawcrootMicrobench.buildTawcrootRecommendation(report(classicRun(), tawcRun()))
        assertTrue(both.startsWith("Hybrid would use:"))
        assertTrue(both.contains("terminal/setup → tawcroot"))
        assertTrue(both.contains("desktop → classic"))
    }

    @Test
    fun reportFormatListsBothRuntimesAndAvailability() {
        val text = TawcrootMicrobench.TawcrootCompareReport(
            target = ProotMicrobench.Target("c1", "Alpine XFCE", "/data/rootfs"),
            classic = classicRun(),
            tawcroot = null,
            tawcrootAvailable = false
        ).format()
        assertTrue(text.contains("Alpine XFCE (c1)"))
        assertTrue(text.contains("tawcroot libs present: false"))
        assertTrue(text.contains("libtawcroot.so not packaged (arm64 only)"))

        val withTawc = report(classicRun(), tawcRun()).format()
        assertTrue(withTawc.contains("classic proot"))
        assertTrue(withTawc.contains("tawcroot"))
        assertTrue(withTawc.contains("Delta"))
        assertTrue(withTawc.contains("Recommendation"))
    }

    @Test
    fun savedReportTextRoundTrips() {
        val text = report(classicRun(), tawcRun()).format()
        TawcrootMicrobench.saveLastTawcrootReport(ctx, text)
        val (loaded, at) = TawcrootMicrobench.loadLastTawcrootReport(ctx)!!
        assertEquals(text, loaded)
        assertTrue(at > 0L)
        TawcrootMicrobench.clearLastTawcrootReport(ctx)
        assertNull(TawcrootMicrobench.loadLastTawcrootReport(ctx))
    }
}
