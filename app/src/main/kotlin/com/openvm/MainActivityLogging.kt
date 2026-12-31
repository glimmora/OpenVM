package com.openvm

import android.util.Log
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Logging */

internal fun MainActivity.logToMini(message: String) {
    val line = SetupLogSupport.formatLogLine(message)
    Log.d("MiniLog", line)
    // Persist every mini-log line so release builds keep the tail after
    // process death (crash, OOM, swiped-away task). Keyed to the installing
    // container during setup, else the active session container.
    try {
        SetupLogPersistor.ensure(this)
        val bucket = installingContainerIdState ?: activeContainerId
        SetupLogPersistor.append(bucket, line)
    } catch (e: Exception) {
        Log.w("MiniLog", "persist mini-log line failed: ${e.message}")
    }
    // Release View Logs: when the mini-log still shows the idle placeholder,
    // hydrate the previous session's persisted tail first so the new line lands
    // in context instead of replacing the only clue of what happened before.
    try {
        if (SetupLogSupport.isPlaceholderLog(setupLogText)) {
            hydrateSetupLogFromPersistor(installingContainerIdState ?: activeContainerId)
        }
    } catch (e: Exception) {
        Log.w("MiniLog", "hydrate mini-log from persistor failed: ${e.message}")
    }
    runOnUiThread {
        appendLogLineToMini(line)
    }
}

internal fun MainActivity.appendLogLineToMini(line: String) {
    if (!isLateInit_tvMiniLog()) return
    SetupLogSupport.appendLogLineToMini(
        line = line,
        tvMiniLog = tvMiniLog,
        miniLogScroll = if (isLateInit_miniLogScroll()) miniLogScroll else null,
        lastMiniLogInteractionTime = lastMiniLogInteractionTime,
        setProgrammaticScroll = { isProgrammaticScroll = it },
        onTextChanged = { setupLogText = it }
    )
}

/**
 * Fill the setup mini-log from the persistent log store — this is what the
 * release "View logs" surface reads (the debug-only in-memory buffer dies with
 * the process). Falls back to the in-memory service buffer via
 * [SetupLogSupport.loadSetupLogText] when the persisted bucket is empty.
 */
internal fun MainActivity.hydrateSetupLogFromPersistor(containerId: String?) {
    try {
        SetupLogPersistor.ensure(this)
    } catch (e: Exception) {
        Log.w("MiniLog", "persistor ensure failed: ${e.message}")
    }
    val text: String
    try {
        text = SetupLogSupport.loadSetupLogText(containerId)
    } catch (e: Exception) {
        Log.w("MiniLog", "load persisted setup log failed: ${e.message}")
        return
    }
    if (text.isBlank()) return
    runOnUiThread {
        try {
            if (!isLateInit_tvMiniLog()) return@runOnUiThread
            tvMiniLog.text = text
            setupLogText = text
            if (isLateInit_miniLogScroll()) {
                miniLogScroll.post { miniLogScroll.fullScroll(View.FOCUS_DOWN) }
            }
        } catch (e: Exception) {
            Log.w("MiniLog", "apply persisted setup log failed: ${e.message}")
        }
    }
}
