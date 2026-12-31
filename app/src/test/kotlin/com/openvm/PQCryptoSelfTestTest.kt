package com.openvm

import com.openvm.pq.PQCryptoSelfTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The runtime self-test must pass on the JVM against the same Bouncy Castle
 * jar the app ships, and cache its result for the availability gate used by
 * the settings screen and the PQ feature gating.
 */
class PQCryptoSelfTestTest {

    @Test
    fun runPassesAllThreeNistAlgorithms() {
        val result = PQCryptoSelfTest.run()

        assertTrue("self-test must pass: ${result.algorithms}", result.ok)
        assertEquals(3, result.algorithms.size)
        assertTrue(result.algorithms.all { it.passed })
        assertEquals(
            listOf("FIPS 203", "FIPS 204", "FIPS 205"),
            result.algorithms.map { it.standard }
        )
        assertEquals(
            listOf("ML-KEM-768", "ML-DSA-65", "SLH-DSA-128s"),
            result.algorithms.map { it.algorithm }
        )
        assertTrue(result.durationMs >= 0)
    }

    @Test
    fun cachedReturnsLastRunResult() {
        val result = PQCryptoSelfTest.run()
        val cached = PQCryptoSelfTest.cached()

        assertNotNull("run() must cache its result", cached)
        assertEquals(result, cached)
    }
}
