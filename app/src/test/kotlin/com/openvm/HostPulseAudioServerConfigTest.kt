package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the security invariants of the host PulseAudio bridge config:
 * loopback-only listen (never 0.0.0.0), loopback-only anonymous ACL, and
 * the fixed port the guest PULSE_SERVER env is baked with.
 */
class HostPulseAudioServerConfigTest {

    @Test
    fun portConstantMatchesGuestBakedEnv() {
        // Guest launch scripts hardcode tcp:127.0.0.1:14713 — the Kotlin
        // constant must stay in sync with them.
        assertEquals(14713, HostPulseAudioServer.TCP_PORT)
    }

    @Test
    fun defaultPaBindsLoopbackOnly() {
        val pa = HostPulseAudioServer.defaultPaConfig()
        assertTrue(pa.contains("module-native-protocol-tcp"))
        assertTrue("must listen on 127.0.0.1", pa.contains("listen=127.0.0.1"))
        assertTrue(
            "must bind the fixed guest-visible port",
            pa.contains("port=${HostPulseAudioServer.TCP_PORT}")
        )
        // Loopback + ACL must never be opened up to every interface.
        assertFalse("never bind 0.0.0.0", pa.contains("0.0.0.0"))
        assertFalse("never open the ACL to all IPs", pa.contains("auth-ip-acl=0.0.0.0"))
        assertFalse("no IPv6 wildcard either", pa.contains("::"))
        assertTrue("anonymous auth must be ACL-scoped to loopback", pa.contains("auth-anonymous=1"))
        assertTrue(pa.contains("auth-ip-acl=127.0.0.1"))
        // Output sink + fail-fast so a module load error kills the daemon
        // instead of a half-started silent server.
        assertTrue(pa.contains("module-aaudio-sink"))
        assertTrue(pa.contains(".fail"))
    }

    @Test
    fun notReadyWhenNoDaemonWasStarted() {
        HostPulseAudioServer.shutdown()
        // No daemon process → never report ready, even if something else
        // happens to answer on the port.
        assertFalse(HostPulseAudioServer.isReady())
    }
}
