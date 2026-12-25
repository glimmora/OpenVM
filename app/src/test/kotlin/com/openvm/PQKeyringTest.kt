package com.openvm

import com.openvm.pq.PQCrypto
import com.openvm.pq.PQKeyring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.util.Base64
import kotlin.io.path.createTempDirectory

/**
 * File-backed keyring coverage on a real temp directory - the exact code path
 * production uses (an Android Context only supplies the directory). Seeds are
 * the source of truth: the public halves and the SLH-DSA certificate must be
 * re-derived deterministically after deletion or corruption, so a second
 * instance always observes the SAME keys.
 */
class PQKeyringTest {

    // Persisted file names mirror PQKeyring's private layout constants.
    private val kemSeedFile = "kem768.seed"
    private val kemPubFile = "kem768.pub"
    private val dsaSeedFile = "mldsa65.seed"
    private val dsaPubFile = "mldsa65.pub"
    private val slhKeyFile = "slhdsa128s.key"
    private val slhPubFile = "slhdsa128s.pub"
    private val certFile = "keyring.cert"

    @Test
    fun ensureKeysCreatesAndCertifiesFullKeyring() {
        val dir = createTempDirectory("pq_keyring_create").toFile()
        try {
            val keys = PQKeyring(dir).ensureKeys()

            assertEquals(PQCrypto.MLKEM768_SEED_BYTES, File(dir, kemSeedFile).length().toInt())
            assertEquals(PQCrypto.MLKEM768_PUBLIC_KEY_BYTES, File(dir, kemPubFile).length().toInt())
            assertEquals(PQCrypto.MLDSA65_SEED_BYTES, File(dir, dsaSeedFile).length().toInt())
            assertEquals(PQCrypto.MLDSA65_PUBLIC_KEY_BYTES, File(dir, dsaPubFile).length().toInt())
            assertTrue(File(dir, slhKeyFile).isFile)
            assertTrue(File(dir, slhPubFile).isFile)

            // Certificate layout: 2-byte big-endian signature length + signature.
            val cert = File(dir, certFile).readBytes()
            val sigLen = ((cert[0].toInt() and 0xFF) shl 8) or (cert[1].toInt() and 0xFF)
            assertEquals(2 + sigLen, cert.size)

            assertTrue(keys.keyringCertified)
            assertEquals(PQCrypto.MLKEM768_PUBLIC_KEY_BYTES, keys.kemPublicKey.size)
            assertEquals(PQCrypto.MLDSA65_PUBLIC_KEY_BYTES, keys.dsaPublicKey.size)
            assertTrue(keys.slhPublicKey.isNotEmpty())
            assertTrue(File(dir, kemPubFile).readBytes().contentEquals(keys.kemPublicKey))
            assertTrue(File(dir, dsaPubFile).readBytes().contentEquals(keys.dsaPublicKey))
            assertTrue(File(dir, slhPubFile).readBytes().contentEquals(keys.slhPublicKey))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun secondKeyringInstanceOnSameDirectoryLoadsSameKeys() {
        val dir = createTempDirectory("pq_keyring_reload").toFile()
        try {
            val first = PQKeyring(dir).ensureKeys()
            val second = PQKeyring(dir).ensureKeys()

            assertTrue(first.keyringCertified)
            assertTrue(second.keyringCertified)
            // Deterministic from the persisted seeds, never regenerated.
            assertTrue(second.kemPublicKey.contentEquals(first.kemPublicKey))
            assertTrue(second.dsaPublicKey.contentEquals(first.dsaPublicKey))
            assertTrue(second.slhPublicKey.contentEquals(first.slhPublicKey))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun corruptedOrDeletedPubFilesHealFromSeeds() {
        val dir = createTempDirectory("pq_keyring_heal").toFile()
        try {
            val original = PQKeyring(dir).ensureKeys()

            // Delete one public key outright, corrupt the other two.
            File(dir, kemPubFile).delete()
            File(dir, dsaPubFile).writeBytes(ByteArray(7) { 0x5A })
            File(dir, slhPubFile).writeBytes(ByteArray(9) { 0x5A })

            // A fresh instance re-derives the public halves from the seeds.
            val healed = PQKeyring(dir).ensureKeys()

            assertEquals(PQCrypto.MLKEM768_PUBLIC_KEY_BYTES, File(dir, kemPubFile).length().toInt())
            assertEquals(PQCrypto.MLDSA65_PUBLIC_KEY_BYTES, File(dir, dsaPubFile).length().toInt())
            assertTrue(File(dir, kemPubFile).readBytes().contentEquals(original.kemPublicKey))
            assertTrue(File(dir, dsaPubFile).readBytes().contentEquals(original.dsaPublicKey))
            assertTrue(File(dir, slhPubFile).readBytes().contentEquals(original.slhPublicKey))

            // The keys themselves never changed - they derive from the seeds.
            assertTrue(healed.kemPublicKey.contentEquals(original.kemPublicKey))
            assertTrue(healed.dsaPublicKey.contentEquals(original.dsaPublicKey))
            assertTrue(healed.slhPublicKey.contentEquals(original.slhPublicKey))
            assertTrue(healed.keyringCertified)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sealToKeyringOpenFromKeyringRoundTrip() {
        val dir = createTempDirectory("pq_keyring_seal").toFile()
        try {
            val keyring = PQKeyring(dir)
            val secret = "guest-password-123".toByteArray()
            val aad = "openvm-guest-pw:container-1".toByteArray()

            val sealed = keyring.sealToKeyring(secret, aad)
            assertTrue(keyring.isSealedString(sealed))
            // Stored form is Base64 of an OPQ1 blob, not the plaintext.
            assertTrue(PQCrypto.isSealedBlob(Base64.getDecoder().decode(sealed)))

            val opened = keyring.openFromKeyring(sealed, aad)
            assertTrue(opened != null && opened.contentEquals(secret))

            // Legacy plaintext and unrelated Base64 are not sealed strings.
            assertFalse(keyring.isSealedString("legacy-plaintext"))
            assertFalse(
                keyring.isSealedString(
                    Base64.getEncoder().encodeToString("hello world".toByteArray())
                )
            )
            assertFalse(keyring.isSealedString(null))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun openFromKeyringWithDifferentAadThrows() {
        val dir = createTempDirectory("pq_keyring_aad").toFile()
        try {
            val keyring = PQKeyring(dir)
            val sealed = keyring.sealToKeyring(
                "secret".toByteArray(),
                "openvm-guest-pw:container-a".toByteArray()
            )
            assertThrows(PQCrypto.PQCryptoException::class.java) {
                keyring.openFromKeyring(sealed, "openvm-guest-pw:container-b".toByteArray())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun dsaSignReturnsVerifiablePublicKeyAndSignature() {
        val dir = createTempDirectory("pq_keyring_sign").toFile()
        try {
            val keyring = PQKeyring(dir)
            val data = "backup-stream-sha256-digest".toByteArray()
            val (publicKey, signature) = keyring.dsaSign(data)

            assertEquals(PQCrypto.MLDSA65_PUBLIC_KEY_BYTES, publicKey.size)
            assertTrue(publicKey.contentEquals(keyring.ensureKeys().dsaPublicKey))
            assertTrue(PQCrypto.dsaVerify(publicKey, data, signature))
            assertFalse(PQCrypto.dsaVerify(publicKey, "tampered".toByteArray(), signature))
        } finally {
            dir.deleteRecursively()
        }
    }
}
