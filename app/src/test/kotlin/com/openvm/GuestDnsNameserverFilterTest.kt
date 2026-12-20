package com.openvm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [GuestDns] feeds /etc/resolv.conf inside the guest rootfs
 * (Bootstrap.setupDNS). Nameserver selection rules:
 *  - never loopback / unspecified / empty,
 *  - never zone-less link-local IPv6 (fe80::/10) or site-local (fec0::/10) —
 *    Android reports those as `fe80::1%wlan0`; the zone is dropped for
 *    resolv.conf and glibc/musl cannot dial a scoped address without it,
 *  - the static fallback is always usable and [GuestDns.resolvers] never
 *    returns an empty list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class GuestDnsNameserverFilterTest {

    @Test
    fun rejectsLoopbackAndUnspecifiedAddresses() {
        assertFalse(GuestDns.isUsableNameserver(""))
        assertFalse(GuestDns.isUsableNameserver("   "))
        assertFalse(GuestDns.isUsableNameserver("127.0.0.1"))
        assertFalse(GuestDns.isUsableNameserver("127.8.8.8"))
        assertFalse(GuestDns.isUsableNameserver("::1"))
        assertFalse(GuestDns.isUsableNameserver("::"))
        assertFalse(GuestDns.isUsableNameserver("0.0.0.0"))
    }

    @Test
    fun rejectsZonelessLinkLocalIpv6() {
        // fe80::/10 — Android's typical on-link IPv6 DNS form.
        for (addr in listOf(
            "fe80::1", "fe80::53", "FE80::1", "fe88::1", "fe90::1",
            "fea0::1", "feb0::1", "febf::ffff"
        )) {
            assertFalse("link-local $addr must be filtered", GuestDns.isUsableNameserver(addr))
        }
        // fec0::/10 site-local
        for (addr in listOf("fec0::1", "fed0::1", "fee0::1", "feff::1")) {
            assertFalse("site-local $addr must be filtered", GuestDns.isUsableNameserver(addr))
        }
    }

    @Test
    fun keepsGlobalIpv6AndOrdinaryIpv4() {
        assertTrue(GuestDns.isUsableNameserver("8.8.8.8"))
        assertTrue(GuestDns.isUsableNameserver("1.1.1.1"))
        assertTrue(GuestDns.isUsableNameserver("192.168.1.1"))
        // Router LAN DNS from the shared host network namespace.
        assertTrue(GuestDns.isUsableNameserver("169.254.127.53"))
        // Global-scope IPv6 (RFC 6604): usable without a zone.
        assertTrue(GuestDns.isUsableNameserver("2001:4860:4860::8888"))
        assertTrue(GuestDns.isUsableNameserver("2606:4700:4700::1111"))
        assertTrue(GuestDns.isUsableNameserver("2a00:1450:4001::1"))
        // Whitespace is tolerated.
        assertTrue(GuestDns.isUsableNameserver(" 8.8.8.8 "))
    }

    @Test
    fun zoneStrippingKeepsGlobalButDropsLinkLocal() {
        // toIp() strips the %zone (Inet6Address carries a numeric scope id in
        // hostAddress like "fe80:0:0:0:0:0:0:1%7"); after stripping, a
        // link-local router advertisement must not survive as a nameserver.
        val linkLocalScoped = java.net.Inet6Address.getByAddress(
            null,
            byteArrayOf(
                0xfe.toByte(), 0x80.toByte(), 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 1
            ),
            7
        )
        assertNull(GuestDns.toIp(linkLocalScoped))
        val global = java.net.InetAddress.getByName("2001:4860:4860:0:0:0:0:8888")
        val globalIp = GuestDns.toIp(global)
        assertTrue("global IPv6 must survive: $globalIp", globalIp != null)
        assertTrue(globalIp!!.startsWith("2001:4860:4860"))
    }

    @Test
    fun staticFallbackItselfPassesTheFilter() {
        assertTrue(GuestDns.FALLBACK.isNotEmpty())
        GuestDns.FALLBACK.forEach { addr ->
            assertTrue(
                "fallback resolver $addr must be usable",
                GuestDns.isUsableNameserver(addr)
            )
        }
    }

    @Test
    fun resolversNeverReturnsEmptyOrUnusableEntries() {
        // Robolectric has no live network → LinkProperties path degrades to
        // the static fallback. The contract (never empty, never unusable) is
        // what Bootstrap.setupDNS relies on when writing resolv.conf.
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val out = GuestDns.resolvers(context)
        assertTrue("resolvers() must never be empty", out.isNotEmpty())
        out.forEach { addr ->
            assertTrue(
                "resolvers() returned unusable entry $addr",
                GuestDns.isUsableNameserver(addr)
            )
        }
    }
}
