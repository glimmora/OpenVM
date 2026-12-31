package com.openvm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openvm.pq.GuestPasswordVault
import com.openvm.pq.PQCryptoSelfTest
import com.openvm.pq.PQKeyring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On-device proof that the bundled Bouncy Castle 1.80 post-quantum engine
 * works without boot-classpath conflicts (E2E workflow, API 30 emulator):
 * the runtime self-test passes all three NIST standards and the guest
 * password vault seals/opens through the real device keyring.
 */
@RunWith(AndroidJUnit4::class)
class PQCryptoAndroidSelfTestTest {

    @Test
    fun pqSelfTestPassesOnDevice() {
        val result = PQCryptoSelfTest.run()

        assertTrue("PQ self-test must pass on device: ${result.algorithms}", result.ok)
        assertEquals(3, result.algorithms.size)
        assertTrue(result.algorithms.all { it.passed })
        assertEquals(
            listOf("ML-KEM-768", "ML-DSA-65", "SLH-DSA-128s"),
            result.algorithms.map { it.algorithm }
        )
    }

    @Test
    fun guestPasswordVaultRoundTripOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val containerId = "pqselftest-${System.currentTimeMillis()}"
        try {
            GuestPasswordVault.store(context, containerId, "device-guest-pw")
            assertTrue(GuestPasswordVault.isSealed(context, containerId))
            assertEquals("device-guest-pw", GuestPasswordVault.load(context, containerId))
        } finally {
            GuestPasswordVault.clear(context, containerId)
            File(context.filesDir, PQKeyring.DIR_NAME).deleteRecursively()
        }
    }
}
