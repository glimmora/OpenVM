package com.openvm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.openvm.pq.GuestPasswordVault
import com.openvm.pq.PQCrypto
import com.openvm.pq.PQKeyring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64

/**
 * Vault behavior under a Robolectric context: guest passwords are sealed to
 * the device PQ keyring (FIPS 203 KEM-DEM), stored Base64-encoded in the
 * container settings prefs under the wizard's pref key, bound to the
 * container id via AES-GCM AAD, with legacy plaintext still loading
 * unchanged. The keyring is exercised through a real directory
 * (context.filesDir) - exactly what production supplies.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class GuestPasswordVaultTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // Force a fresh device keyring so tests stay independent of any
        // filesDir reuse across Robolectric test methods.
        File(context.filesDir, PQKeyring.DIR_NAME).deleteRecursively()
    }

    private fun containerId(): String = "vaulttest-${System.nanoTime()}"

    /** Container settings prefs, addressed by the literal on-disk name. */
    private fun prefs(id: String) =
        context.getSharedPreferences("container_${id}_settings", Context.MODE_PRIVATE)

    private fun storedPrefValue(id: String): String {
        val stored = prefs(id).getString(GuestAccountManager.PREF_GUEST_PASSWORD, null)
        assertNotNull("guest password pref must be stored for $id", stored)
        return stored!!
    }

    @Test
    fun storeThenLoadRoundTrip() {
        val id = containerId()
        GuestPasswordVault.store(context, id, "s3cret-guest-pw")
        assertEquals("s3cret-guest-pw", GuestPasswordVault.load(context, id))
    }

    @Test
    fun storedPrefIsSealedBlobNotPlaintext() {
        val id = containerId()
        val password = "hunter2-guest-pw"
        GuestPasswordVault.store(context, id, password)

        val stored = storedPrefValue(id)
        assertNotEquals("plaintext must never be stored directly", password, stored)
        val raw = Base64.getDecoder().decode(stored)
        assertTrue(PQCrypto.isSealedBlob(raw))
        assertEquals(PQCrypto.SEALED_MAGIC, raw.copyOfRange(0, 4).decodeToString())

        // The blob opens through the device keyring with the container AAD.
        val keyring = PQKeyring(PQKeyring.defaultDir(context.filesDir))
        val opened = keyring.openFromKeyring(
            stored,
            "openvm-guest-pw:$id".toByteArray()
        )
        assertEquals(password, opened?.toString(Charsets.UTF_8))
    }

    @Test
    fun legacyPlaintextLoadsUnchanged() {
        val id = containerId()
        prefs(id).edit()
            .putString(GuestAccountManager.PREF_GUEST_PASSWORD, "legacy-plain-pw")
            .commit()

        assertEquals("legacy-plain-pw", GuestPasswordVault.load(context, id))
        assertFalse(GuestPasswordVault.isSealed(context, id))
    }

    @Test
    fun sealedValueFromContainerADoesNotOpenAsContainerB() {
        val a = containerId()
        val b = containerId()
        GuestPasswordVault.store(context, a, "password-for-a")
        val sealedForA = storedPrefValue(a)
        assertTrue(GuestPasswordVault.isSealed(context, a))

        // Copy the sealed blob into another container's prefs: the AAD binds
        // it to container A, so loading it as B must yield null.
        prefs(b).edit()
            .putString(GuestAccountManager.PREF_GUEST_PASSWORD, sealedForA)
            .commit()
        assertNull(GuestPasswordVault.load(context, b))
        // The original container still opens its own blob.
        assertEquals("password-for-a", GuestPasswordVault.load(context, a))
    }

    @Test
    fun clearRemovesStoredPassword() {
        val id = containerId()
        GuestPasswordVault.store(context, id, "to-be-cleared")
        assertNotNull(GuestPasswordVault.load(context, id))

        GuestPasswordVault.clear(context, id)
        assertNull(GuestPasswordVault.load(context, id))
        assertNull(prefs(id).getString(GuestAccountManager.PREF_GUEST_PASSWORD, null))
        assertFalse(GuestPasswordVault.isSealed(context, id))
    }

    @Test
    fun isSealedReflectsStorageForm() {
        val sealedId = containerId()
        GuestPasswordVault.store(context, sealedId, "sealed-pw")
        assertTrue(GuestPasswordVault.isSealed(context, sealedId))

        val legacyId = containerId()
        prefs(legacyId).edit()
            .putString(GuestAccountManager.PREF_GUEST_PASSWORD, "plain")
            .commit()
        assertFalse(GuestPasswordVault.isSealed(context, legacyId))

        val emptyId = containerId()
        assertFalse(GuestPasswordVault.isSealed(context, emptyId))
    }
}
