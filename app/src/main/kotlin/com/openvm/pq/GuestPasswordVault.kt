package com.openvm.pq

import android.content.Context
import android.util.Log
import java.nio.charset.StandardCharsets

/**
 * Post-quantum at-rest protection for the guest account password a user sets
 * in the install wizard / new-container sheet.
 *
 * Values are sealed to the device ML-KEM-768 keyring (FIPS 203 KEM-DEM with
 * HKDF-SHA256 + AES-256-GCM) and stored Base64-encoded in the container
 * settings prefs. Legacy plaintext values (written by older app versions)
 * still load unchanged; they are transparently upgraded to sealed form the
 * next time a write happens. The sealed blob is bound to its container id via
 * AES-GCM AAD, so a blob copied into another container's prefs fails to open.
 *
 * If the PQ engine is unavailable on a device, the vault degrades to exactly
 * the legacy behavior (plaintext storage in app-private prefs) instead of
 * breaking installs — availability is reported by [PQCryptoSelfTest].
 */
object GuestPasswordVault {

    private const val TAG = "GuestPasswordVault"

    fun prefsName(containerId: String): String = "container_${containerId}_settings"

    private fun keyring(context: Context): PQKeyring =
        PQKeyring.forDir(PQKeyring.defaultDir(context.filesDir))

    private fun aad(containerId: String): ByteArray =
        "openvm-guest-pw:$containerId".toByteArray(StandardCharsets.US_ASCII)

    /**
     * Persist the wizard-chosen password, sealed to the device keyring when PQ
     * crypto is available (falls back to legacy plaintext otherwise).
     */
    fun store(context: Context, containerId: String, password: String) {
        val value = try {
            keyring(context).sealToKeyring(
                password.toByteArray(StandardCharsets.UTF_8),
                aad(containerId)
            )
        } catch (e: Exception) {
            Log.w(TAG, "PQ seal unavailable, storing legacy plaintext: ${e.message}")
            password
        }
        context.getSharedPreferences(prefsName(containerId), Context.MODE_PRIVATE)
            .edit()
            .putString(com.openvm.GuestAccountManager.PREF_GUEST_PASSWORD, value)
            .apply()
    }

    /**
     * Load a stored password: sealed blobs are opened with the device keyring;
     * legacy plaintext is returned as-is; null when nothing (or only an
     * unopenable blob) is stored.
     */
    fun load(context: Context, containerId: String): String? {
        val stored = try {
            context.getSharedPreferences(prefsName(containerId), Context.MODE_PRIVATE)
                .getString(com.openvm.GuestAccountManager.PREF_GUEST_PASSWORD, null)
        } catch (_: Exception) {
            return null
        }
        if (stored.isNullOrEmpty()) return null
        return unwrap(context, containerId, stored)
    }

    /**
     * Turn a raw pref value into the plaintext password, or null. Sealed
     * values that fail to open (wrong keyring, tampering) yield null — the
     * install flow then falls back to its default account handling instead of
     * provisioning a corrupt value.
     */
    fun unwrap(context: Context, containerId: String, stored: String): String? {
        val keyring = keyring(context)
        if (!keyring.isSealedString(stored)) return stored
        return try {
            keyring.openFromKeyring(stored, aad(containerId))
                ?.toString(StandardCharsets.UTF_8)
        } catch (e: PQCrypto.PQCryptoException) {
            Log.w(TAG, "Sealed guest password failed to open: ${e.message}")
            null
        }
    }

    /** True when the stored pref value is a PQ-sealed blob. */
    fun isSealed(context: Context, containerId: String): Boolean = try {
        val stored = context.getSharedPreferences(prefsName(containerId), Context.MODE_PRIVATE)
            .getString(com.openvm.GuestAccountManager.PREF_GUEST_PASSWORD, null)
        stored != null && keyring(context).isSealedString(stored)
    } catch (_: Exception) {
        false
    }

    /** Remove any stored password (called once it has been provisioned). */
    fun clear(context: Context, containerId: String) {
        try {
            context.getSharedPreferences(prefsName(containerId), Context.MODE_PRIVATE)
                .edit()
                .remove(com.openvm.GuestAccountManager.PREF_GUEST_PASSWORD)
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "clear failed: ${e.message}")
        }
    }
}
