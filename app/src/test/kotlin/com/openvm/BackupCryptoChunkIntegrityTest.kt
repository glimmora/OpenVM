package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * v2 chunked-GCM framing: per-chunk IV uniqueness, per-file random salt,
 * per-chunk tamper detection and truncation handling. AES/GCM runs on the
 * plain JVM (javax.crypto) — the on-device variant lives in
 * [BackupCryptoAndroidTest].
 */
class BackupCryptoChunkIntegrityTest {

    private class Chunk(val iv: ByteArray, val packed: ByteArray)

    private fun parseV2Frame(blob: ByteArray): Pair<ByteArray, List<Chunk>> {
        assertEquals(BackupCrypto.MAGIC_V2, blob.copyOfRange(0, 5).decodeToString())
        val salt = blob.copyOfRange(5, 21)
        var i = 21
        val chunkSize = readBeInt(blob, i)
        assertEquals(BackupCrypto.CHUNK_BYTES, chunkSize)
        i += 4
        val chunks = ArrayList<Chunk>()
        while (i < blob.size) {
            val iv = blob.copyOfRange(i, i + 12)
            i += 12
            val packedLen = readBeInt(blob, i)
            i += 4
            assertTrue("packed chunk must carry at least a GCM tag", packedLen >= 16)
            chunks.add(Chunk(iv, blob.copyOfRange(i, i + packedLen)))
            i += packedLen
        }
        assertEquals("parser must consume the whole blob", blob.size, i)
        return salt to chunks
    }

    private fun readBeInt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun encrypt(plain: ByteArray, password: String = "frame-pw"): ByteArray {
        val out = ByteArrayOutputStream()
        BackupCrypto.encrypt(ByteArrayInputStream(plain), out, password)
        return out.toByteArray()
    }

    private fun decrypt(blob: ByteArray, password: String): String {
        val out = ByteArrayOutputStream()
        BackupCrypto.decrypt(ByteArrayInputStream(blob), out, password)
        return out.toString(Charsets.UTF_8.name())
    }

    @Test
    fun everyChunkGetsItsOwnRandomIv() {
        val plain = ByteArray(BackupCrypto.CHUNK_BYTES + BackupCrypto.CHUNK_BYTES / 2) { i ->
            (i % 251).toByte()
        }
        val (_, chunks) = parseV2Frame(encrypt(plain))
        assertEquals("1.5 chunks of payload → 2 framed chunks", 2, chunks.size)
        // Framing math: a full chunk is ciphertext + 16-byte GCM tag.
        assertEquals(BackupCrypto.CHUNK_BYTES + 16, chunks[0].packed.size)
        val ivs = chunks.map { it.iv.contentToString() }
        assertEquals("IVs must never repeat within one key", 2, ivs.toSet().size)
    }

    @Test
    fun saltDiffersBetweenEncryptionsOfSamePlaintext() {
        val plain = "same plaintext".toByteArray()
        val blob1 = encrypt(plain)
        val blob2 = encrypt(plain)
        val (salt1, _) = parseV2Frame(blob1)
        val (salt2, _) = parseV2Frame(blob2)
        assertFalse("per-file salt must be random", salt1.contentEquals(salt2))
        assertFalse(blob1.contentEquals(blob2))
        // Both must still round-trip with the same password.
        assertEquals("same plaintext", decrypt(blob1, "frame-pw"))
        assertEquals("same plaintext", decrypt(blob2, "frame-pw"))
    }

    @Test
    fun flippedCiphertextByteInAnyChunkFailsAsWrongPassword() {
        val plain = ByteArray(BackupCrypto.CHUNK_BYTES + 128) { 7 }
        val blob = encrypt(plain)
        val (_, chunks) = parseV2Frame(blob)
        assertTrue(chunks.size >= 2)
        // Locate the second chunk inside the raw blob and flip one ciphertext byte.
        val secondIv = chunks[1].iv
        val idx = indexOf(blob, secondIv)
        assertTrue(idx > 0)
        val tampered = blob.copyOf()
        tampered[idx + 12 + 4 + 8] = (tampered[idx + 12 + 4 + 8].toInt() xor 0x40).toByte()
        try {
            decrypt(tampered, "frame-pw")
            fail("tampered chunk 2 ciphertext must not decrypt")
        } catch (expected: BackupCrypto.WrongPasswordException) {
            // clean failure, not a corruption error
        }
    }

    @Test
    fun flippedIvByteFailsAsWrongPassword() {
        val blob = encrypt("iv-tamper-probe".toByteArray())
        val tampered = blob.copyOf()
        // Stream layout: MAGIC(5) + salt(16) + chunkSize(4) → first chunk IV at 25.
        // Flipping the chunkSize byte instead (index 21) turns the header into a
        // bomb claim and fails the size sanity check, not the auth tag.
        tampered[25] = (tampered[25].toInt() xor 0x01).toByte() // first chunk IV byte
        try {
            decrypt(tampered, "frame-pw")
            fail("tampered IV must not decrypt")
        } catch (expected: BackupCrypto.WrongPasswordException) {
        }
    }

    @Test
    fun bogusChunkSizeHeaderIsRejected() {
        val blob = encrypt("header-tamper".toByteArray())
        val zeroed = blob.copyOf().also {
            it[21] = 0
            it[22] = 0
            it[23] = 0
            it[24] = 0
        }
        try {
            decrypt(zeroed, "frame-pw")
            fail("chunkSize 0 must be rejected")
        } catch (expected: IllegalArgumentException) {
        }
        val nineMb = blob.copyOf().also {
            it[21] = 0x00
            it[22] = 0x90.toByte()
            it[23] = 0x00
            it[24] = 0x00 // 9 MiB > cap
        }
        try {
            decrypt(nineMb, "frame-pw")
            fail("oversized chunkSize must be rejected")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun truncationInsideChunkIsRejected() {
        val plain = ByteArray(BackupCrypto.CHUNK_BYTES + 2048) { 3 }
        val blob = encrypt(plain)
        val truncated = blob.copyOf(blob.size - 10)
        try {
            decrypt(truncated, "frame-pw")
            fail("mid-chunk truncation must fail")
        } catch (expected: IllegalArgumentException) {
            assertEquals("Truncated encrypted backup", expected.message)
        }
    }

    @Test
    fun trailingGarbageAfterLastChunkIsRejected() {
        val blob = encrypt("trailing".toByteArray())
        val tampered = blob + ByteArray(12) + byteArrayOf(0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        try {
            decrypt(tampered, "frame-pw")
            fail("appended data after the final chunk must fail")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun multiChunkWrongPasswordFailsCleanly() {
        val plain = ByteArray(BackupCrypto.CHUNK_BYTES + 11) { 9 }
        val blob = encrypt(plain, "right-password")
        try {
            decrypt(blob, "wrong-password")
            fail("wrong password must fail on a multi-chunk archive")
        } catch (expected: BackupCrypto.WrongPasswordException) {
        }
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
