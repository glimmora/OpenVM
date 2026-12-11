package com.openvm

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Logging */

internal fun MainActivity.logToMini(message: String) {
    val line = SetupLogSupport.formatLogLine(message)
    Log.d("MiniLog", line)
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
