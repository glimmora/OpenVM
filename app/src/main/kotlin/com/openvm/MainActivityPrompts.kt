package com.openvm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Prompts */

internal fun MainActivity.showChoicePrompt(step: Bootstrap.SetupStep, choices: List<Bootstrap.Choice>) {
    runOnUiThread {
        SetupPromptUi.showChoicePrompt(
            context = this,
            promptContainer = promptContainer,
            tvStepDescription = tvStepDescription,
            step = step,
            choices = choices,
            onConsumed = {
                pendingStep = null
                pendingChoices = null
            }
        )
    }
}

internal fun MainActivity.showInputPrompt(step: Bootstrap.SetupStep, title: String, hint: String) {
    runOnUiThread {
        SetupPromptUi.showInputPrompt(
            context = this,
            promptContainer = promptContainer,
            tvStepDescription = tvStepDescription,
            step = step,
            title = title,
            hint = hint,
            onConsumed = {
                pendingStep = null
                pendingInputHint = null
            }
        )
    }
}

internal fun MainActivity.getStepTitle(step: Bootstrap.SetupStep): String = SetupPromptUi.getStepTitle(step)

internal fun MainActivity.setupTerminalInput() {
    TerminalInputSupport.setupTerminalInput(
        etTerminalInput = etTerminalInput,
        isResetting = { isResettingTerminalInputText },
        setResetting = { isResettingTerminalInputText = it },
        writeToTerminal = { writeToTerminal(it) },
        applicationCursor = {
            terminalSessions.getOrNull(activeSessionIndex)?.emulator?.applicationCursorKeys == true
        },
        applicationKeypad = {
            terminalSessions.getOrNull(activeSessionIndex)?.emulator?.applicationKeypad == true
        }
    )
}

internal fun MainActivity.onTerminalKeyPressed(keyName: String) {
    val session = terminalSessions.getOrNull(activeSessionIndex)
    val appCursor = session?.emulator?.applicationCursorKeys == true
    TerminalInputSupport.onTerminalKeyPressed(
        keyName = keyName,
        writeToTerminal = { writeToTerminal(it) },
        toggleCtrl = { isCtrlActive = !isCtrlActive },
        toggleAlt = { isAltActive = !isAltActive },
        toggleShift = { isShiftActive = !isShiftActive },
        toggleFn = { isFnActive = !isFnActive },
        applicationCursor = appCursor,
        onCopy = { copyActiveTerminalSelection() },
        onPaste = { pasteIntoActiveTerminal() }
    )
}

internal fun MainActivity.copyActiveTerminalSelection() {
    val session = terminalSessions.getOrNull(activeSessionIndex) ?: return
    val text = session.transcriptText()
    if (text.isBlank()) return
    TerminalClipboard.writeText(this, text)
    if (!isFinishing && !isDestroyed) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Terminal")
            .setMessage("Copied")
            .setPositiveButton("OK", null)
            .show()
    }
}

internal fun MainActivity.pasteIntoActiveTerminal() {
    val session = terminalSessions.getOrNull(activeSessionIndex) ?: return
    val payload = TerminalClipboard.pastePayload(this, session.emulator.bracketedPaste)
    if (payload.isNotEmpty()) writeToTerminal(payload)
}

internal fun MainActivity.onGuiKeyPressed(keyName: String) {
    GuiKeySupport.onGuiKeyPressed(
        keyName = keyName,
        lorieView = lorieView,
        isGuiCtrlActive = { isGuiCtrlActive },
        setGuiCtrlActive = { isGuiCtrlActive = it },
        isGuiAltActive = { isGuiAltActive },
        setGuiAltActive = { isGuiAltActive = it },
        isGuiShiftActive = { isGuiShiftActive },
        setGuiShiftActive = { isGuiShiftActive = it },
        isGuiFnActive = { isGuiFnActive },
        setGuiFnActive = { isGuiFnActive = it }
    )
}
