package com.openvm

import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Local crash-report queueing round-trip: pending reports live in
 * SharedPreferences only, prompts honor "Don't ask again", and the
 * user-submitted save path routes through TelemetryManager (on-device).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CrashReportCoordinatorTest {

    private lateinit var context: android.content.Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        TelemetryManager.resetForTests(context)
        CrashReportCoordinator.setNeverPrompt(context, false)
        CrashReportCoordinator.clearPending(context)
    }

    private fun sampleReport(
        kind: String = "app_crash",
        exitCode: Int? = null,
        activeDistro: String? = "debian",
        userExplanation: String? = null
    ): CrashReportCoordinator.PendingReport {
        return CrashReportCoordinator.PendingReport(
            kind = kind,
            activeDistro = activeDistro,
            exitCode = exitCode,
            containerName = "dev-box",
            guiMode = "wayland",
            recoveryAttempted = true,
            exceptionClass = "java.lang.IllegalStateException",
            exceptionMessage = "boom",
            stacktraceSnippet = "at Foo.bar(Foo.kt:1)",
            sessionLogs = "line1\nline2",
            summary = "The app hit an unexpected error.",
            queuedAtMs = 1234L,
            userExplanation = userExplanation
        )
    }

    @Test
    fun queueAndPeekRoundTripsAllFields() {
        CrashReportCoordinator.queuePending(context, sampleReport())
        val pending = CrashReportCoordinator.peekPending(context)
        assertNotNull(pending)
        pending!!
        assertEquals("app_crash", pending.kind)
        assertEquals("debian", pending.activeDistro)
        assertNull("null exit code must stay null (not 0)", pending.exitCode)
        assertEquals("dev-box", pending.containerName)
        assertEquals("wayland", pending.guiMode)
        assertTrue(pending.recoveryAttempted)
        assertEquals("java.lang.IllegalStateException", pending.exceptionClass)
        assertEquals("boom", pending.exceptionMessage)
        assertEquals("at Foo.bar(Foo.kt:1)", pending.stacktraceSnippet)
        assertEquals("line1\nline2", pending.sessionLogs)
        assertEquals("The app hit an unexpected error.", pending.summary)
        assertEquals(1234L, pending.queuedAtMs)
        assertNull(pending.userExplanation)
    }

    @Test
    fun nonNullExitCodeSurvivesRoundTrip() {
        CrashReportCoordinator.queuePending(context, sampleReport(kind = "distro_crash", exitCode = 137))
        val pending = CrashReportCoordinator.peekPending(context)
        assertNotNull(pending)
        assertEquals(137, pending!!.exitCode)
    }

    @Test
    fun neverPromptBlocksQueueing() {
        CrashReportCoordinator.setNeverPrompt(context, true)
        CrashReportCoordinator.queuePending(context, sampleReport())
        assertNull(CrashReportCoordinator.peekPending(context))
        assertTrue(CrashReportCoordinator.neverPrompt(context))
    }

    @Test
    fun neverPromptDefaultsToFalse() {
        assertFalse(CrashReportCoordinator.neverPrompt(context))
    }

    @Test
    fun clearPendingRemovesReport() {
        CrashReportCoordinator.queuePending(context, sampleReport())
        assertNotNull(CrashReportCoordinator.peekPending(context))
        CrashReportCoordinator.clearPending(context)
        assertNull(CrashReportCoordinator.peekPending(context))
    }

    @Test
    fun longSessionLogsAreTailTruncatedOnQueue() {
        val longLog = buildString {
            repeat(2000) { i -> appendLine("log-line-$i") }
        } // > 8000 chars
        assertTrue(longLog.length > 8000)
        CrashReportCoordinator.queuePending(context, sampleReport().copy(sessionLogs = longLog))
        val pending = CrashReportCoordinator.peekPending(context)
        assertNotNull(pending)
        assertEquals(8000, pending!!.sessionLogs!!.length)
        // The TAIL is kept (most recent lines), not the head.
        assertTrue(pending.sessionLogs!!.endsWith("log-line-1999"))
        assertFalse(pending.sessionLogs!!.startsWith("log-line-0"))
    }

    @Test
    fun corruptPendingJsonIsDroppedAndCleared() {
        CrashReportCoordinator.queuePending(context, sampleReport())
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString("pending_crash_report_json", "{not json")
            .commit()
        assertNull(CrashReportCoordinator.peekPending(context))
        // Bad entry was removed so later launches do not retry parsing it.
        assertNull(
            PreferenceManager.getDefaultSharedPreferences(context)
                .getString("pending_crash_report_json", null)
        )
    }

    @Test
    fun submitTracksOnDeviceCrashEventAndClearsPending() {
        val report = sampleReport(kind = "distro_crash", exitCode = 137)
        CrashReportCoordinator.queuePending(context, report)
        var done = false
        CrashReportCoordinator.submit(context, report, "  repro steps  ") {
            done = it
        }
        assertTrue(done)
        assertEquals(TelemetryManager.EVENT_CRASH_REPORT, TelemetryManager.lastTrackedEventType)
        assertFalse(TelemetryManager.lastTrackSkipped)
        assertTrue(TelemetryManager.lastPayloadKeys.contains("user_note"))
        assertTrue(TelemetryManager.lastPayloadKeys.contains("user_submitted"))
        assertTrue(TelemetryManager.lastPayloadKeys.contains("container_name"))
        assertTrue(TelemetryManager.lastPayloadKeys.contains("exit_code"))
        assertNull(CrashReportCoordinator.peekPending(context))
    }

    @Test
    fun dialogTitleDistinguishesOomKillFromOtherStops() {
        assertEquals(
            "Android stopped the desktop",
            CrashReportCoordinator.dialogTitle(sampleReport(kind = "distro_crash", exitCode = 137))
        )
        assertEquals(
            "Linux desktop stopped",
            CrashReportCoordinator.dialogTitle(sampleReport(kind = "distro_crash", exitCode = 1))
        )
        assertEquals(
            "Save crash report?",
            CrashReportCoordinator.dialogTitle(sampleReport(kind = "app_crash"))
        )
    }

    @Test
    fun dialogBodyForDistroCrashLeadsWithExplanationAndStaysLocal() {
        val body = CrashReportCoordinator.buildDialogBody(
            sampleReport(kind = "distro_crash", userExplanation = "Android ran low on memory.")
        )
        assertTrue(body.startsWith("Android ran low on memory."))
        assertTrue(body.contains("stays on this device"))
        assertTrue(body.contains("No personal files"))
    }

    @Test
    fun dialogBodyForAppCrashMentionsDistroAndSummary() {
        val body = CrashReportCoordinator.buildDialogBody(sampleReport())
        assertTrue(body.contains("(debian)"))
        assertTrue(body.contains("The app hit an unexpected error."))
        assertTrue(body.contains("stays on this device"))
    }

    @Test
    fun dialogBodyWithoutDistroDoesNotPrintNull() {
        val body = CrashReportCoordinator.buildDialogBody(sampleReport(activeDistro = null))
        assertFalse(body.contains("(null)"))
        assertTrue(body.startsWith("A crash was detected"))
    }
}
