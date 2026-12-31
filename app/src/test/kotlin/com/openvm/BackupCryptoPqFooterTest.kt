package com.openvm

import com.openvm.pq.PQCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * v3 backup format ([BackupCrypto.MAGIC_V3]): the password-based chunked
 * AES-GCM stream plus the post-quantum ML-DSA-65 (FIPS 204) authenticity
 * footer, exercised with a real [PQCrypto] keypair so every roundtrip runs
 * the exact Bouncy Castle code path shipped in the app.
 *
 * Stream layout parsed by this test:
 *   MAGIC_V3(5) | salt(16) | chunkSize(4) |
 *   per chunk: iv(12) | packedLen(4) | GCM(ct|tag) |
 *   FOOTER_MAGIC(12) | pubLen(2) | publicKey | sigLen(2) | signature
 *
 * The signed digest domain is salt || chunkSize || chunks || FOOTER_MAGIC on
 * BOTH sides: the version magic is written raw (the reader consumes it before
 * hashing starts) and the footer magic is digested last (the reader hashes it
 * as a would-be IV before switching its digest off). An earlier revision of
 * the writer hashed the version magic and signed before the footer magic,
 * which made every well-formed footer fail verification — the two roundtrip
 * tests below pin the corrected domain.
 */
class BackupCryptoPqFooterTest {

    companion object {
        /** One real ML-DSA-65 keypair per test class (keygen is the slow part). */
        private val dsaPair: PQCrypto.DsaKeyPair = PQCrypto.generateDsaKeyPair()

        private val signer = BackupCrypto.PqBackupSigner { digest ->
            BackupCrypto.PqBackupSignature(
                dsaPair.publicKey,
                PQCrypto.dsaSign(dsaPair.seed, digest)
            )
        }
    }

    private class Chunk(val packedStart: Int, val packed: ByteArray)

    private class Frame(
        val chunks: List<Chunk>,
        val footerStart: Int,
        val publicKey: ByteArray,
        val signature: ByteArray
    )

    /**
     * Parse a v3 stream the same way the reader does: the footer begins where
     * the FOOTER_MAGIC sits in the slot of the next chunk's IV.
     */
    private fun parseV3(blob: ByteArray): Frame {
        assertEquals(BackupCrypto.MAGIC_V3, blob.copyOfRange(0, 5).decodeToString())
        assertEquals(BackupCrypto.CHUNK_BYTES, readBeInt(blob, 21))
        val footerMagic = BackupCrypto.FOOTER_MAGIC.toByteArray(Charsets.US_ASCII)
        var i = 25 // MAGIC_V3(5) + salt(16) + chunkSize(4)
        val chunks = ArrayList<Chunk>()
        while (!blob.copyOfRange(i, i + 12).contentEquals(footerMagic)) {
            i += 12 // chunk IV
            val packedLen = readBeInt(blob, i)
            i += 4
            chunks.add(Chunk(i, blob.copyOfRange(i, i + packedLen)))
            i += packedLen
        }
        var j = i + 12 // skip the footer magic
        val pubLen = readBeShort(blob, j)
        j += 2
        val pub = blob.copyOfRange(j, j + pubLen)
        j += pubLen
        val sigLen = readBeShort(blob, j)
        j += 2
        val sigEnd = j + sigLen
        assertEquals("footer must end exactly at EOF", blob.size, sigEnd)
        return Frame(chunks, i, pub, blob.copyOfRange(j, sigEnd))
    }

    private fun readBeInt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun readBeShort(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun encryptV3(plain: ByteArray, password: String = "footer-pw"): ByteArray {
        val out = ByteArrayOutputStream()
        BackupCrypto.encrypt(ByteArrayInputStream(plain), out, password, signer)
        return out.toByteArray()
    }

    private fun decryptCapturing(
        blob: ByteArray,
        password: String = "footer-pw"
    ): Pair<ByteArray, BackupCrypto.PqBackupInfo?> {
        var info: BackupCrypto.PqBackupInfo? = null
        val out = ByteArrayOutputStream()
        BackupCrypto.decrypt(ByteArrayInputStream(blob), out, password) { captured ->
            info = captured
        }
        return out.toByteArray() to info
    }

    @Test
    fun v3RoundTripSmallBackupWithPqFooter() {
        val plain = ByteArray(100) { (it % 97).toByte() }
        val blob = encryptV3(plain)
        assertEquals(BackupCrypto.MAGIC_V3, blob.copyOfRange(0, 5).decodeToString())

        val dir = createTempDirectory("ovbk_pq_small").toFile()
        try {
            val enc = File(dir, "small" + BackupCrypto.FILE_SUFFIX).apply { writeBytes(blob) }
            assertTrue(BackupCrypto.isEncryptedFile(enc))
            val plainFile = File(dir, "plain.tar.gz").apply { writeBytes(ByteArray(64) { 1 }) }
            assertFalse(BackupCrypto.isEncryptedFile(plainFile))
        } finally {
            dir.deleteRecursively()
        }

        val (decrypted, info) = try {
            decryptCapturing(blob)
        } catch (expected: BackupCrypto.PQTamperedBackupException) {
            fail(
                "v3 backup with a well-formed PQ footer must decrypt and verify, got: " +
                    "${expected.message}. The writer/reader digest domains disagree " +
                    "(see class KDoc)"
            )
            return
        }
        assertTrue(decrypted.contentEquals(plain))
        assertNotNull("callback must report PqBackupInfo for a v3 stream", info)
        info?.let {
            assertTrue(it.verified)
            assertTrue(it.publicKey.contentEquals(dsaPair.publicKey))
        }
    }

    @Test
    fun v3MultiChunkBackupRoundTripVerified() {
        val plain = ByteArray(BackupCrypto.CHUNK_BYTES + BackupCrypto.CHUNK_BYTES / 2) { i ->
            (i % 251).toByte()
        }
        val blob = encryptV3(plain)
        val frame = parseV3(blob)
        assertEquals("1.5 chunks of payload must frame as 2 chunks", 2, frame.chunks.size)

        val (decrypted, info) = try {
            decryptCapturing(blob)
        } catch (expected: BackupCrypto.PQTamperedBackupException) {
            fail(
                "v3 multi-chunk backup with a well-formed PQ footer must decrypt and " +
                    "verify, got: ${expected.message}. The writer/reader digest domains " +
                    "disagree (see class KDoc)"
            )
            return
        }
        assertTrue(decrypted.contentEquals(plain))
        assertNotNull("callback must report PqBackupInfo for a v3 stream", info)
        info?.let {
            assertTrue(it.verified)
            assertTrue(it.publicKey.contentEquals(dsaPair.publicKey))
        }
    }

    @Test
    fun v3TamperedCiphertextMidStreamFailsAsWrongPassword() {
        val plain = ByteArray(BackupCrypto.CHUNK_BYTES + BackupCrypto.CHUNK_BYTES / 2) { i ->
            (i % 251).toByte()
        }
        val blob = encryptV3(plain)
        val frame = parseV3(blob)

        // The exact middle of the stream must sit inside a chunk ciphertext -
        // never in the footer or a framing field (asserted, not assumed).
        val mid = blob.size / 2
        assertTrue(
            frame.chunks.any { mid >= it.packedStart && mid < it.packedStart + it.packed.size }
        )
        val tampered = blob.copyOf()
        tampered[mid] = (tampered[mid].toInt() xor 0x40).toByte()
        try {
            decryptCapturing(tampered)
            fail("tampered ciphertext must not decrypt")
        } catch (expected: BackupCrypto.WrongPasswordException) {
            // A flipped GCM ciphertext byte fails the tag and surfaces as a
            // wrong-password failure, not as a corruption crash.
        }
    }

    @Test
    fun v3TamperedFooterSignatureThrowsPqTampered() {
        val blob = encryptV3(ByteArray(100) { (it % 97).toByte() })
        val frame = parseV3(blob)
        assertTrue(frame.publicKey.contentEquals(dsaPair.publicKey))

        // Flip a byte inside the signature - the tail of the footer.
        val signatureStart = blob.size - frame.signature.size
        val flipAt = blob.size - 1
        assertTrue("flip must land inside the footer signature", flipAt >= signatureStart)
        val tampered = blob.copyOf()
        tampered[flipAt] = (tampered[flipAt].toInt() xor 0x5A).toByte()

        try {
            decryptCapturing(tampered)
            fail("tampered PQ footer must be rejected")
        } catch (expected: BackupCrypto.PQTamperedBackupException) {
        }
    }

    @Test
    fun v3FooterTruncatedOffStillDecryptsUnverified() {
        val plain = ByteArray(100) { (it % 97).toByte() }
        val blob = encryptV3(plain)
        val frame = parseV3(blob)

        // Simulate a writer crash after the chunks but before the footer: the
        // restore still works, it just reports the backup as unverified.
        val truncated = blob.copyOf(frame.footerStart)
        val (decrypted, info) = decryptCapturing(truncated)
        assertTrue(decrypted.contentEquals(plain))
        assertNotNull("truncated v3 stream must still report an unverified footer", info)
        info?.let {
            assertFalse(it.verified)
            assertEquals(0, it.publicKey.size)
        }
    }

    @Test
    fun v2LegacyStreamDecryptsWithoutInvokingPqCallback() {
        val plain = "legacy-v2-payload".toByteArray()
        val out = ByteArrayOutputStream()
        BackupCrypto.encrypt(ByteArrayInputStream(plain), out, "footer-pw")
        val blob = out.toByteArray()
        assertEquals(BackupCrypto.MAGIC_V2, blob.copyOfRange(0, 5).decodeToString())

        var callbackCount = 0
        val decrypted = ByteArrayOutputStream()
        BackupCrypto.decrypt(ByteArrayInputStream(blob), decrypted, "footer-pw") {
            callbackCount++
        }
        assertTrue(decrypted.toByteArray().contentEquals(plain))
        // v2 streams carry no PQ footer, so decrypt() never invokes the
        // callback for them - callers treat "no callback" as "unsigned".
        assertEquals(0, callbackCount)
    }

    @Test
    fun v1LegacySingleBlobStillDecrypts() {
        val plain = "v1-legacy-backup".toByteArray()
        val out = ByteArrayOutputStream()
        BackupCrypto.encryptV1(ByteArrayInputStream(plain), out, "footer-pw")
        val blob = out.toByteArray()
        assertEquals(BackupCrypto.MAGIC, blob.copyOfRange(0, 5).decodeToString())

        val decrypted = ByteArrayOutputStream()
        BackupCrypto.decrypt(ByteArrayInputStream(blob), decrypted, "footer-pw")
        assertTrue(decrypted.toByteArray().contentEquals(plain))
    }

    @Test
    fun v3WrongPasswordFailsAsWrongPasswordException() {
        val blob = encryptV3("secret-payload".toByteArray(), "right-pw")
        try {
            decryptCapturing(blob, "wrong-pw")
            fail("wrong password must not decrypt a v3 backup")
        } catch (expected: BackupCrypto.WrongPasswordException) {
        }
    }
}
