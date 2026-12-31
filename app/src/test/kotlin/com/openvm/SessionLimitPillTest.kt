package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionLimitPillTest {

    @Test
    fun pillWidthDependsOnExpandedAndPhase() {
        assertEquals(160, sessionLimitPillWidthDp(menuExpanded = true, showCountdown = true, phase = SessionLimitPillPhase.Critical))
        assertEquals(96, sessionLimitPillWidthDp(menuExpanded = false, showCountdown = false, phase = SessionLimitPillPhase.Warning))
        assertEquals(156, sessionLimitPillWidthDp(menuExpanded = false, showCountdown = true, phase = SessionLimitPillPhase.Warning))
        assertEquals(188, sessionLimitPillWidthDp(menuExpanded = false, showCountdown = true, phase = SessionLimitPillPhase.Critical))
    }
}
