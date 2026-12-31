package com.openvm

import android.app.Service
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Restart semantics of the embedded X server service.
 *
 * START_STICKY redelivers a **null** intent after Android kills the `:x11`
 * process — the X server would then reboot without TMPDIR/XKB_CONFIG_ROOT and
 * X0 never binds (native start() falls back to unusable tmp paths). The
 * allowed-session mode must therefore be START_REDELIVER_INTENT so the last
 * container intent (with its tmpdir extras) is replayed.
 */
class X11ServiceStartModeTest {

    @Test
    fun allowedSessionRedeliversLastIntent() {
        assertEquals(
            Service.START_REDELIVER_INTENT,
            X11Service.startModeForGate(allowed = true)
        )
    }

    @Test
    fun allowedSessionIsNotStickyWithNullIntent() {
        assertNotEquals(
            Service.START_STICKY,
            X11Service.startModeForGate(allowed = true)
        )
    }

    @Test
    fun deniedSessionNeverRestarts() {
        assertEquals(
            Service.START_NOT_STICKY,
            X11Service.startModeForGate(allowed = false)
        )
    }

    @Test
    fun androidStartModeConstantValues() {
        // Documented numeric contract (framework constants are inlined).
        assertEquals(1, Service.START_STICKY)
        assertEquals(2, Service.START_NOT_STICKY)
        assertEquals(3, Service.START_REDELIVER_INTENT)
    }
}
