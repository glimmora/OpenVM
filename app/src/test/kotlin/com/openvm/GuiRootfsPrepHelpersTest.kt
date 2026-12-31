package com.openvm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure resolv.conf validation used by the GUI rootfs prep ([GuiRootfsPrep]'s
 * dynamic guest DNS): only a real non-loopback nameserver counts as valid, so
 * a systemd-resolved stub (127.0.0.53) or corrupt file is rewritten while a
 * user/DHCP configuration is preserved.
 */
class GuiRootfsPrepHelpersTest {

    @Test
    fun publicNameserverIsValid() {
        assertTrue(resolvConfHasValidNameserver("nameserver 8.8.8.8\n"))
        assertTrue(resolvConfHasValidNameserver("nameserver 192.168.1.1\n"))
        assertTrue(resolvConfHasValidNameserver("nameserver 2001:4860:4860::8888\n"))
        assertTrue(resolvConfHasValidNameserver("nameserver 10.0.0.1"))
    }

    @Test
    fun loopbackAndAnyAddressAreNotValid() {
        // systemd-resolved stub / dnsmasq — must be replaced with device resolvers.
        assertFalse(resolvConfHasValidNameserver("nameserver 127.0.0.53\n"))
        assertFalse(resolvConfHasValidNameserver("nameserver 127.0.0.1\n"))
        assertFalse(resolvConfHasValidNameserver("nameserver 0.0.0.0\n"))
        assertFalse(resolvConfHasValidNameserver("nameserver ::\n"))
        assertFalse(resolvConfHasValidNameserver("nameserver ::1\n"))
    }

    @Test
    fun onePublicServerAmongLoopbackIsValid() {
        assertTrue(resolvConfHasValidNameserver("nameserver 127.0.0.53\nnameserver 1.1.1.1\n"))
    }

    @Test
    fun commentsSearchAndEmptyFilesAreNotValid() {
        assertFalse(resolvConfHasValidNameserver(""))
        assertFalse(resolvConfHasValidNameserver("# nameserver commented out\n"))
        assertFalse(resolvConfHasValidNameserver("search example.com\n"))
        assertFalse(resolvConfHasValidNameserver("nameserver\n"))
    }

    @Test
    fun nameserverKeywordIsCaseInsensitiveAndWhitespaceTolerant() {
        assertTrue(resolvConfHasValidNameserver("  NAMESERVER   8.8.8.8  \n"))
        assertFalse(resolvConfHasValidNameserver("nameservers 8.8.8.8\n"))
    }
}
