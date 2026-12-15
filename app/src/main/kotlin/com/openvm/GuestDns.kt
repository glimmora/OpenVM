package com.openvm

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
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
 *     source, but it requires **ACCESS_NETWORK_STATE**, which is NOT yet declared
 *     in AndroidManifest.xml (manifest is owned by I-05/integrator — they must add
 *     `<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />`).
 *     Until the permission lands we gate on
 *     [ContextCompat.checkSelfPermission] and swallow [SecurityException], so this
 *     path lights up automatically once the manifest is fixed — no code change needed.
 *  2. `WifiManager.connectionInfo.dns1/dns2` — needs only ACCESS_WIFI_STATE which is
 *     already granted (deprecated but functional; Wi-Fi DHCP DNS).
 *  3. Static fallback (never returns an empty list).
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
        fromWifiDhcp(appCtx)?.let { return it }
        return FALLBACK
    }

    /**
     * 1) ConnectivityManager LinkProperties — requires ACCESS_NETWORK_STATE.
     * Gated on checkSelfPermission (auto-improves once I-05/integrator adds the
     * permission to the manifest) and hardened against SecurityException.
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
            // ACCESS_NETWORK_STATE still missing — fall through to Wi-Fi DHCP.
            return null
        } catch (e: Exception) {
            Log.w(TAG, "LinkProperties DNS: ${e.message}")
            return null
        }
    }

    /**
     * 2) Wi-Fi DHCP DNS — ACCESS_WIFI_STATE is already in the manifest.
     * `connectionInfo`/`dns1` are deprecated since API 31 but still functional
     * and are the only option that needs no extra permission.
     */
    @Suppress("DEPRECATION")
    private fun fromWifiDhcp(ctx: Context): List<String>? {
        return try {
            val wm = ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
            val info = wm.connectionInfo ?: return null
            listOf(info.dns1, info.dns2)
                .filter { it != 0 }
                .map { intToIp(it) }
                .filter(::isUsableNameserver)
                .takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            Log.w(TAG, "WifiManager DNS: ${e.message}")
            null
        }
    }

    /** InetAddress → usable IP string (strip IPv6 zone like `fe80::1%wlan0`). */
    private fun toIp(addr: InetAddress?): String? {
        val host = addr?.hostAddress ?: return null
        val ip = host.substringBefore('%')
        return ip.takeIf { isUsableNameserver(it) }
    }

    /** DHCP int (little-endian) → dotted quad. */
    private fun intToIp(v: Int): String =
        "${v and 0xff}.${v shr 8 and 0xff}.${v shr 16 and 0xff}.${v shr 24 and 0xff}"

    /** Reject loopback / unspecified / empty nameservers. */
    private fun isUsableNameserver(ip: String): Boolean {
        val v = ip.trim()
        if (v.isEmpty()) return false
        if (v == "0.0.0.0" || v == "::" || v == "::1") return false
        if (v.startsWith("127.")) return false
        return true
    }
}
