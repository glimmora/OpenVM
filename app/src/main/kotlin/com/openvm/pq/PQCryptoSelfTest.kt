package com.openvm.pq

import java.security.SecureRandom

/**
 * Runtime post-quantum self-test and availability gate.
 *
 * On every platform we expect the three NIST standards to pass; the gate
 * exists so that an unexpected device issue (for example an OEM build whose
 * boot classpath interferes with the bundled Bouncy Castle) degrades
 * gracefully: features keep working with their legacy path and the settings
 * screen reports which algorithm is unavailable, instead of the app crashing.
 *
 * The same checks run in CI unit tests (PQCryptoTest) against the real jar,
 * so a regression in the shipped dependency fails the build, not the user.
 */
object PQCryptoSelfTest {

    data class AlgorithmStatus(
        /** NIST standard identifier, e.g. "FIPS 203". */
        val standard: String,
        /** Algorithm name, e.g. "ML-KEM-768". */
        val algorithm: String,
        val passed: Boolean,
        /** Human-readable explanation for the status row. */
        val detail: String
    )

    data class Result(
        val ok: Boolean,
        val algorithms: List<AlgorithmStatus>,
        val durationMs: Long
    )

    @Volatile
    private var lastResult: Result? = null

    /** Last [run] result, or null when the self-test has not run yet. */
    fun cached(): Result? = lastResult

    /**
     * Run the full KAT-style roundtrip suite. Safe to call from any thread;
     * typical duration is well under a second on a modern device.
     */
    fun run(): Result {
        val started = System.currentTimeMillis()
        val random = SecureRandom()
        val algorithms = listOf(
            kemStatus(random),
            dsaStatus(random),
            slhStatus(random)
        )
        val result = Result(
            ok = algorithms.all { it.passed },
            algorithms = algorithms,
            durationMs = System.currentTimeMillis() - started
        )
        lastResult = result
        return result
    }

    /** True when the post-quantum engine passed its last self-test. */
    fun isAvailable(): Boolean = lastResult?.ok ?: run().ok

    private fun kemStatus(random: SecureRandom): AlgorithmStatus {
        return try {
            val kp = PQCrypto.generateKemKeyPair(random)
            val (secret, encapsulation) = PQCrypto.kemEncapsulate(kp.publicKey, random)
            val opened = PQCrypto.kemDecapsulate(kp.seed, encapsulation)
            require(opened.contentEquals(secret)) { "shared secret mismatch" }
            // FIPS 203 implicit rejection: a wrong seed yields a *different*
            // secret rather than an error — the KEM itself must never throw.
            val otherSeed = PQCrypto.generateKemKeyPair(random).seed
            val wrong = PQCrypto.kemDecapsulate(otherSeed, encapsulation)
            require(!wrong.contentEquals(secret)) { "implicit rejection broken" }
            // Full KEM-DEM seal/open roundtrip with tamper detection.
            val sealed = PQCrypto.seal("openvm-pq".toByteArray(), kp.publicKey, aad(), random)
            val plain = PQCrypto.unseal(sealed, kp.seed, aad())
            require(plain.contentEquals("openvm-pq".toByteArray())) { "seal roundtrip failed" }
            val tampered = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
            runCatching { PQCrypto.unseal(tampered, kp.seed, aad()) }
                .onSuccess { throw IllegalStateException("tampered blob opened") }
            AlgorithmStatus(
                "FIPS 203",
                "ML-KEM-768",
                true,
                "KEM roundtrip, implicit rejection, KEM-DEM seal + tamper detection OK"
            )
        } catch (t: Throwable) {
            AlgorithmStatus("FIPS 203", "ML-KEM-768", false, t.message ?: t.javaClass.simpleName)
        }
    }

    private fun dsaStatus(random: SecureRandom): AlgorithmStatus {
        return try {
            val kp = PQCrypto.generateDsaKeyPair(random)
            val message = "openvm-mldsa-selftest".toByteArray()
            val signature = PQCrypto.dsaSign(kp.seed, message)
            require(PQCrypto.dsaVerify(kp.publicKey, message, signature)) { "verify failed" }
            require(!PQCrypto.dsaVerify(kp.publicKey, "tampered".toByteArray(), signature)) {
                "tampered message verified"
            }
            require(
                PQCrypto.dsaPublicKeyFromSeed(kp.seed).contentEquals(kp.publicKey)
            ) { "deterministic public key mismatch" }
            AlgorithmStatus(
                "FIPS 204",
                "ML-DSA-65",
                true,
                "sign/verify, tamper rejection, deterministic key derivation OK"
            )
        } catch (t: Throwable) {
            AlgorithmStatus("FIPS 204", "ML-DSA-65", false, t.message ?: t.javaClass.simpleName)
        }
    }

    private fun slhStatus(random: SecureRandom): AlgorithmStatus {
        return try {
            val kp = PQCrypto.generateSlhKeyPair(random)
            val message = "openvm-slhdsa-selftest".toByteArray()
            val signature = PQCrypto.slhSign(kp.privateKey, message)
            require(PQCrypto.slhVerify(kp.publicKey, message, signature)) { "verify failed" }
            require(!PQCrypto.slhVerify(kp.publicKey, "tampered".toByteArray(), signature)) {
                "tampered message verified"
            }
            require(
                PQCrypto.slhPublicKeyFromPrivate(kp.privateKey).contentEquals(kp.publicKey)
            ) { "public key derivation mismatch" }
            AlgorithmStatus(
                "FIPS 205",
                "SLH-DSA-128s",
                true,
                "hash-based sign/verify + tamper rejection OK (keyring certification)"
            )
        } catch (t: Throwable) {
            AlgorithmStatus("FIPS 205", "SLH-DSA-128s", false, t.message ?: t.javaClass.simpleName)
        }
    }

    private fun aad(): ByteArray = "openvm-selftest".toByteArray()
}
