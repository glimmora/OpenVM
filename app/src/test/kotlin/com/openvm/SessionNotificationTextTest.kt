package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure helpers behind the persistent "session active" notification:
 * live terminal shells (guest launchers minus the desktop launcher) and the
 * notification content line for desktop/terminal combinations.
 */
class SessionNotificationTextTest {

    @Test
    fun liveTerminalShellCountSubtractsTheDesktopLauncher() {
        assertEquals(0, liveTerminalShellCount(0, desktopActive = false))
        assertEquals(1, liveTerminalShellCount(1, desktopActive = false))
        assertEquals(3, liveTerminalShellCount(3, desktopActive = false))
        // a desktop session runs its own single guest launcher — not a terminal
        assertEquals(2, liveTerminalShellCount(3, desktopActive = true))
        assertEquals(0, liveTerminalShellCount(1, desktopActive = true))
        assertEquals(0, liveTerminalShellCount(0, desktopActive = true))
    }

    @Test
    fun desktopWithLiveTerminalsCombinesBothInOneLine() {
        assertEquals(
            "Debian · desktop + 1 terminal(s)",
            sessionNotificationText("Debian", desktopActive = true, terminalCount = 1)
        )
        assertEquals(
            "Debian · desktop + 2 terminal(s)",
            sessionNotificationText("Debian", desktopActive = true, terminalCount = 2)
        )
    }

    @Test
    fun desktopOnlyAndTerminalOnlyVariants() {
        assertEquals(
            "Alpine · desktop only",
            sessionNotificationText("Alpine", desktopActive = true, terminalCount = 0)
        )
        assertEquals(
            "Alpine · terminal only",
            sessionNotificationText("Alpine", desktopActive = false, terminalCount = 1)
        )
        assertEquals(
            "Alpine · 2 terminals",
            sessionNotificationText("Alpine", desktopActive = false, terminalCount = 2)
        )
        assertEquals(
            "Alpine · 3 terminals",
            sessionNotificationText("Alpine", desktopActive = false, terminalCount = 3)
        )
    }

    @Test
    fun idleSessionFallsBackToTheGenericLine() {
        assertEquals(
            "Kali · session active",
            sessionNotificationText("Kali", desktopActive = false, terminalCount = 0)
        )
    }

    @Test
    fun notificationTitleConstantIsStable() {
        assertEquals("OpenVM session active", SessionNotificationManager.NOTIFICATION_TITLE)
    }
}
