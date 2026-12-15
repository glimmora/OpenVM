package com.openvm

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.util.Log
import androidx.core.content.ContextCompat
import java.net.InetAddress

/**
 * Dynamic guest DNS (I-08): resolves the *device's current* DNS servers so the
 * guest rootfs can use them instead of a hardcoded pair.
 *
 * CONTRACT — must stay exactly this shape (called by Bootstrap.setupDNS / I-01
 * and [GuiSessionManager.ensureGuestDns]):
 *
 * `object GuestDns { fun resolvers(context: Context): List<String> }`
 *
 * Resolution order:
 *  1. `ConnectivityManager.getLinkProperties(activeNetwork)?.dnsServers` — the best
 *     source. Requires **ACCESS_NETWORK_STATE**, which is declared in
 *     AndroidManifest.xml (normal permission, granted at install time). Still gated
 *     on [ContextCompat.checkSelfPermission] with a [SecurityException] guard so
 *     stripped/forked builds degrade gracefully.
 *  2. Static fallback (never returns an empty list).
 *
 * Never returns loopback / 0.0.0.0 addresses, and never returns an empty list.
 */
object GuestDns {

    private const val TAG = "GuestDns"

    /** Static fallback when no device resolver could be resolved. */
    val FALLBACK: List<String> = listOf("1.1.1.1", "8.8.8.8")

    /**
     * The device's current DNS resolvers, best-effort, never empty.
     * Elements are plain IP strings usable in an `/etc/resolv.conf`
     * `nameserver` line (IPv6 zone suffixes stripped).
     */
    fun resolvers(context: Context): List<String> {
        val appCtx = context.applicationContext
        fromLinkProperties(appCtx)?.let { return it }
        return FALLBACK
    }

    /**
     * 1) ConnectivityManager LinkProperties — requires ACCESS_NETWORK_STATE
     *      (a normal permission, declared in the manifest; gated on
     *      checkSelfPermission and hardened against SecurityException).
     */
    private fun fromLinkProperties(ctx: Context): List<String>? {
        try {
            val granted = ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.ACCESS_NETWORK_STATE
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return null

            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null

            val out = LinkedHashSet<String>()
            cm.getLinkProperties(cm.activeNetwork)
                ?.dnsServers
                ?.mapNotNull { toIp(it) }
                ?.let(out::addAll)

            // Active network may be null right after a network switch — scan all.
            if (out.isEmpty()) {
                for (network in cm.allNetworks) {
                    cm.getLinkProperties(network)
                        ?.dnsServers
                        ?.mapNotNull { toIp(it) }
                        ?.let(out::addAll)
                    if (out.isNotEmpty()) break
                }
            }
            return out.toList().takeIf { it.isNotEmpty() }
        } catch (_: SecurityException) {
            // ACCESS_NETWORK_STATE missing (stripped fork) — use the static fallback.
            return null
        } catch (e: Exception) {
            Log.w(TAG, "LinkProperties DNS: ${e.message}")
            return null
        }
    }

    /** InetAddress → usable IP string (strip IPv6 zone like `fe80::1%wlan0`). */
    private fun toIp(addr: InetAddress?): String? {
        val host = addr?.hostAddress ?: return null
        val ip = host.substringBefore('%')
        return ip.takeIf { isUsableNameserver(it) }
    }

    /** Reject loopback / unspecified / empty nameservers. */
    private fun isUsableNameserver(ip: String): Boolean {
        val v = ip.trim()
        if (v.isEmpty()) return false
        if (v == "0.0.0.0" || v == "::" || v == "::1") return false
        if (v.startsWith("127.")) return false
        return true
    }
}
