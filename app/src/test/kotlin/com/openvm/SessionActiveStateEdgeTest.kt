package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SessionActiveState edge cases: an install in flight must not surface the
 * guest runtime as a live shell (the install's own proot is not a session),
 * while real terminal tabs still count; blank candidates fall through the
 * memory → keep-alive → prefs chain.
 */
class SessionActiveStateEdgeTest {

    private fun snapshot(
        isInstalling: Boolean,
        terminalSessionsRunning: Boolean,
        guestRuntimeRunning: Boolean = true,
        hasActiveContainerId: Boolean = true
    ) = computeSessionActiveSnapshot(
        isX11Started = false,
        isX11SessionAlive = false,
        lorieConnected = false,
        displayServerRunning = false,
        waylandRunning = false,
        terminalSessionsRunning = terminalSessionsRunning,
        guestRuntimeRunning = guestRuntimeRunning,
        hasActiveContainerId = hasActiveContainerId,
        isInstalling = isInstalling
    )

    @Test
    fun installingContainerDoesNotCountAsALiveShellFromGuestEvidence() {
        // handleOnInstall binds the container id while SetupForegroundService
        // runs its own guest — that must not light up "Terminal running".
        val s = snapshot(isInstalling = true, terminalSessionsRunning = false)
        assertFalse(s.isGuiActive)
        assertFalse(s.isShellActive)
    }

    @Test
    fun realTerminalSessionsStillCountWhileInstalling() {
        val s = snapshot(isInstalling = true, terminalSessionsRunning = true)
        assertFalse(s.isGuiActive)
        assertTrue(s.isShellActive)
    }

    @Test
    fun guestEvidenceWithoutActiveContainerIdIsNotAShell() {
        val s = snapshot(
            isInstalling = false,
            terminalSessionsRunning = false,
            guestRuntimeRunning = true,
            hasActiveContainerId = false
        )
        assertFalse(s.isShellActive)
    }

    @Test
    fun blankCandidatesFallThroughToTheNextSource() {
        assertEquals("k", pickActiveContainerCandidate("   ", "k", "p"))
        assertEquals("p", pickActiveContainerCandidate("   ", "  ", "p"))
        assertNull(pickActiveContainerCandidate("   ", "  ", " "))
    }
}
