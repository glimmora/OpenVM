package com.openvm

import com.openvm.pq.PQCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * JVM coverage for the post-quantum engine ([PQCrypto]) against the exact
 * Bouncy Castle 1.80 classes the app ships: FIPS 203 ML-KEM-768 key exchange,
 * FIPS 204 ML-DSA-65 and FIPS 205 SLH-DSA-128s signatures, HKDF-SHA256 and
 * the OPQ1 KEM-DEM sealed-blob format. Wire sizes are pinned to the NIST
 * parameter sets so a dependency bump cannot silently resize key material.
 */
class PQCryptoTest {

    // ------------------------------------------------------------------
    // FIPS 203 - ML-KEM-768
    // ------------------------------------------------------------------

    @Test
    fun mlKem768KeyPairSizesMatchFips203() {
        val kp = PQCrypto.generateKemKeyPair()
        assertEquals("ML-KEM-768 seed (d, z) is 64 bytes", 64, kp.seed.size)
        assertEquals("ML-KEM-768 public key is 1184 bytes", 1184, kp.publicKey.size)
    }

    @Test
    fun mlKem768EncapsulateSizesAndDecapsulateRoundTrip() {
        val kp = PQCrypto.generateKemKeyPair()
        val (secret, encapsulation) = PQCrypto.kemEncapsulate(kp.publicKey)
        assertEquals("shared secret is 256-bit", 32, secret.size)
        assertEquals("ML-KEM-768 ciphertext is 1088 bytes", 1088, encapsulation.size)
        val opened = PQCrypto.kemDecapsulate(kp.seed, encapsulation)
        assertTrue(opened.contentEquals(secret))
    }

    @Test
    fun mlKem768DecapsulateWithDifferentSeedDiffers() {
        val kp = PQCrypto.generateKemKeyPair()
        val other = PQCrypto.generateKemKeyPair()
        val (secret, encapsulation) = PQCrypto.kemEncapsulate(kp.publicKey)
        // FIPS 203 implicit rejection: a mismatched seed yields a different
        // 32-byte secret instead of an error - integrity is the DEM's job.
        val wrong = PQCrypto.kemDecapsulate(other.seed, encapsulation)
        assertEquals(32, wrong.size)
        assertFalse(wrong.contentEquals(secret))
    }

    // ------------------------------------------------------------------
    // OPQ1 KEM-DEM sealing
    // ------------------------------------------------------------------

    @Test
    fun sealUnsealRoundTripWithAad() {
        val kp = PQCrypto.generateKemKeyPair()
        val plaintext = "guest-password-payload".toByteArray()
        val aad = "openvm-guest-pw:container-1".toByteArray()

        val sealed = PQCrypto.seal(plaintext, kp.publicKey, aad)
        assertTrue(PQCrypto.isSealedBlob(sealed))
        assertTrue(PQCrypto.unseal(sealed, kp.seed, aad).contentEquals(plaintext))

        // The default empty AAD round-trips as well.
        val noAad = PQCrypto.seal(plaintext, kp.publicKey)
        assertTrue(PQCrypto.unseal(noAad, kp.seed).contentEquals(plaintext))
    }

    @Test
    fun unsealTamperedLastByteThrows() {
        val kp = PQCrypto.generateKemKeyPair()
        val sealed = PQCrypto.seal("payload".toByteArray(), kp.publicKey, "aad".toByteArray())
        val tampered = sealed.copyOf().also {
            it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte()
        }
        assertThrows(PQCrypto.PQCryptoException::class.java) {
            PQCrypto.unseal(tampered, kp.seed, "aad".toByteArray())
        }
    }

    @Test
    fun unsealTruncatedBlobThrows() {
        val kp = PQCrypto.generateKemKeyPair()
        val sealed = PQCrypto.seal("payload".toByteArray(), kp.publicKey)
        assertThrows(PQCrypto.PQCryptoException::class.java) {
            PQCrypto.unseal(sealed.copyOf(sealed.size - 1), kp.seed)
        }
        assertThrows(PQCrypto.PQCryptoException::class.java) {
            PQCrypto.unseal(ByteArray(0), kp.seed)
        }
    }

    @Test
    fun unsealWithWrongAadThrows() {
        val kp = PQCrypto.generateKemKeyPair()
        val sealed = PQCrypto.seal("payload".toByteArray(), kp.publicKey, "container-a".toByteArray())
        assertThrows(PQCrypto.PQCryptoException::class.java) {
            PQCrypto.unseal(sealed, kp.seed, "container-b".toByteArray())
        }
    }

    @Test
    fun isSealedBlobDetectsMagic() {
        val kp = PQCrypto.generateKemKeyPair()
        assertTrue(PQCrypto.isSealedBlob(PQCrypto.seal("x".toByteArray(), kp.publicKey)))
        assertFalse(PQCrypto.isSealedBlob("hello world".toByteArray()))
        assertFalse(PQCrypto.isSealedBlob("OPQ".toByteArray()))
        assertFalse(PQCrypto.isSealedBlob("OPQ2-not-a-sealed-blob".toByteArray()))
        assertFalse(PQCrypto.isSealedBlob(ByteArray(0)))
    }

    // ------------------------------------------------------------------
    // FIPS 204 - ML-DSA-65
    // ------------------------------------------------------------------

    @Test
    fun mlDsa65SignVerifyRoundTrip() {
        val kp = PQCrypto.generateDsaKeyPair()
        assertEquals("ML-DSA-65 seed is 32 bytes", 32, kp.seed.size)
        assertEquals("ML-DSA-65 public key is 1952 bytes", 1952, kp.publicKey.size)
        val message = "openvm-backup-manifest".toByteArray()
        val signature = PQCrypto.dsaSign(kp.seed, message)
        assertEquals("FIPS 204 ML-DSA-65 signature is 3309 bytes", 3309, signature.size)
        assertTrue(PQCrypto.dsaVerify(kp.publicKey, message, signature))
    }

    @Test
    fun mlDsa65RejectsTamperedMessageAndWrongSignature() {
        val kp = PQCrypto.generateDsaKeyPair()
        val message = "authentic-message".toByteArray()
        val signature = PQCrypto.dsaSign(kp.seed, message)

        assertFalse(PQCrypto.dsaVerify(kp.publicKey, "tampered".toByteArray(), signature))
        val wrongSignature = PQCrypto.dsaSign(kp.seed, "different-message".toByteArray())
        assertFalse(PQCrypto.dsaVerify(kp.publicKey, message, wrongSignature))
        // Malformed signatures fail cleanly instead of throwing.
        assertFalse(PQCrypto.dsaVerify(kp.publicKey, message, ByteArray(signature.size)))
    }

    @Test
    fun mlDsa65PublicKeyFromSeedIsDeterministic() {
        val kp = PQCrypto.generateDsaKeyPair()
        val derived = PQCrypto.dsaPublicKeyFromSeed(kp.seed)
        assertTrue(derived.contentEquals(kp.publicKey))
        assertTrue(PQCrypto.dsaPublicKeyFromSeed(kp.seed).contentEquals(derived))
    }

    // ------------------------------------------------------------------
    // FIPS 205 - SLH-DSA-128s
    // ------------------------------------------------------------------

    @Test
    fun slhDsa128sSignVerifyRoundTripAndTamperRejection() {
        val kp = PQCrypto.generateSlhKeyPair()
        val message = "openvm-keyring-manifest".toByteArray()
        val signature = PQCrypto.slhSign(kp.privateKey, message)
        assertEquals("FIPS 205 SLH-DSA-128s signature is 7856 bytes", 7856, signature.size)
        assertTrue(PQCrypto.slhVerify(kp.publicKey, message, signature))
        assertFalse(PQCrypto.slhVerify(kp.publicKey, "tampered".toByteArray(), signature))
    }

    @Test
    fun slhDsa128sPublicKeyFromPrivateMatches() {
        val kp = PQCrypto.generateSlhKeyPair()
        assertTrue(PQCrypto.slhPublicKeyFromPrivate(kp.privateKey).contentEquals(kp.publicKey))
    }

    // ------------------------------------------------------------------
    // SP 800-56C HKDF-SHA256
    // ------------------------------------------------------------------

    @Test
    fun hkdfIsDeterministicInfoSensitiveAnd32Bytes() {
        val ikm = ByteArray(32) { (it + 1).toByte() }
        val salt = "openvm-salt".toByteArray()

        val first = PQCrypto.hkdf(ikm, salt, "info-a".toByteArray())
        val second = PQCrypto.hkdf(ikm, salt, "info-a".toByteArray())
        assertEquals(32, first.size)
        assertTrue(first.contentEquals(second))

        val otherInfo = PQCrypto.hkdf(ikm, salt, "info-b".toByteArray())
        assertFalse(first.contentEquals(otherInfo))
    }
}
