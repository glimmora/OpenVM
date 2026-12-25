package com.openvm

import com.openvm.pq.PQCrypto
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-based AES-256-GCM for environment backups.
 *
 * New writes use [MAGIC_V2] chunked GCM so a multi-hundred-MB archive never
 * sits in a Conscrypt ByteArrayOutputStream (Crash L). [MAGIC] v1 files still
 * decrypt for older small backups.
 *
 * v3 ([MAGIC_V3]) adds a post-quantum authenticity footer: the whole encrypted
 * stream is SHA-256-hashed while written, and the hash is signed with the
 * device ML-DSA-65 key (NIST FIPS 204). The footer carries the signer's public
 * key, so any device can verify the backup's origin before spending minutes
 * decrypting a multi-GB archive. Confidentiality stays password-based, keeping
 * backups portable across devices. Tampered footer -> [PQTamperedBackupException].
 */
object BackupCrypto {
    const val MAGIC = "PLBK1"
    const val MAGIC_V2 = "PLBK2"
    const val MAGIC_V3 = "PLBK3"

    /**
     * Start of the post-quantum (ML-DSA-65) authenticity footer. Exactly
     * IV_LEN (12) bytes so the reader can detect it in the slot where the
     * next chunk's IV would begin without over-consuming footer fields.
     */
    const val FOOTER_MAGIC = "PQD1-MLDSA65"
    private val FOOTER_MAGIC_BYTES = FOOTER_MAGIC.toByteArray(Charsets.US_ASCII)
    private val FOOTER_MAGIC_PREFIX = FOOTER_MAGIC_BYTES.copyOfRange(0, 4)
    const val FILE_SUFFIX = ".ovbk"

    // legacy .plbk kept readable for old backups
    const val LEGACY_FILE_SUFFIX = ".plbk"
    const val ITERATIONS = 100_000
    internal const val CHUNK_BYTES = 1024 * 1024
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128
    private const val MAGIC_LEN = 5

    class WrongPasswordException : Exception("Wrong backup password")

    /** The backup's post-quantum footer failed verification — tampering or corruption. */
    class PQTamperedBackupException(message: String) : Exception(message)

    /** A post-quantum signature produced by the device ML-DSA-65 keyring. */
    data class PqBackupSignature(val publicKey: ByteArray, val signature: ByteArray)

    /** Signs the SHA-256 digest of an encrypted backup stream (FIPS 204). */
    fun interface PqBackupSigner {
        fun sign(streamDigest: ByteArray): PqBackupSignature
    }

    /** Verification outcome reported while decrypting a v3 backup. */
    data class PqBackupInfo(val publicKey: ByteArray, val verified: Boolean)

    fun isEncryptedName(name: String): Boolean {
        return name.endsWith(FILE_SUFFIX, ignoreCase = true) ||
            name.endsWith(LEGACY_FILE_SUFFIX, ignoreCase = true)
    }

    fun isEncryptedFile(file: File): Boolean {
        if (!file.isFile || file.length() < MAGIC_LEN + SALT_LEN) return false
        return file.inputStream().use { input ->
            val magic = readExactOrNull(input, MAGIC_LEN) ?: return@use false
            val s = magic.decodeToString()
            s == MAGIC || s == MAGIC_V2 || s == MAGIC_V3
        }
    }

    fun encrypt(
        input: InputStream,
        output: OutputStream,
        password: String,
        pqSigner: PqBackupSigner? = null
    ) {
        require(password.isNotEmpty()) { "Password required" }
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(password, salt)
        val digester = if (pqSigner != null) MessageDigest.getInstance("SHA-256") else null
        // Signed digest domain (must match the reader exactly): the version
        // magic is NOT hashed — decrypt() consumes it before the v3 reader
        // starts hashing — so v3 writes it raw, then digests salt, chunkSize,
        // every chunk and finally the 12-byte footer magic (which the reader
        // consumes as a would-be IV before switching its digest off).
        output.write((if (digester != null) MAGIC_V3 else MAGIC_V2).toByteArray(Charsets.US_ASCII))
        val sink: OutputStream = if (digester != null) {
            DigestOutputStream(output, digester)
        } else {
            output
        }
        sink.write(salt)
        writeInt(sink, CHUNK_BYTES)
        val plain = ByteArray(CHUNK_BYTES)
        while (true) {
            val n = readAtMost(input, plain)
            if (n <= 0) break
            val iv = freshIv(digester != null)
            val cipher = gcm(Cipher.ENCRYPT_MODE, key, iv)
            val packed = cipher.doFinal(plain, 0, n)
            sink.write(iv)
            writeInt(sink, packed.size)
            sink.write(packed)
        }
        if (pqSigner != null && digester != null) {
            // The 12-byte footer magic goes through the digest LAST — the
            // reader has hashed it as a would-be IV by the time it verifies.
            sink.write(FOOTER_MAGIC_BYTES)
            val signature = pqSigner.sign(digester.digest())
            require(signature.publicKey.size in 512..8192) { "PQ footer public key size invalid" }
            require(signature.signature.size in 1024..16384) { "PQ footer signature size invalid" }
            // Footer body is written raw — it is not part of the signed digest.
            writeShort(output, signature.publicKey.size)
            output.write(signature.publicKey)
            writeShort(output, signature.signature.size)
            output.write(signature.signature)
            sink.flush()
        }
    }

    fun decrypt(
        input: InputStream,
        output: OutputStream,
        password: String,
        onPqSignature: ((PqBackupInfo) -> Unit)? = null
    ) {
        require(password.isNotEmpty()) { "Password required" }
        val magic = readExact(input, MAGIC_LEN).decodeToString()
        when (magic) {
            MAGIC_V3 -> decryptV3(input, output, password, onPqSignature)
            MAGIC_V2 -> decryptV2(input, output, password)
            MAGIC -> decryptV1(input, output, password)
            else -> throw IllegalArgumentException("Not an encrypted OpenVM backup")
        }
    }

    fun encryptFile(src: File, dest: File, password: String, pqSigner: PqBackupSigner? = null) {
        try {
            src.inputStream().use { input ->
                dest.outputStream().use { output -> encrypt(input, output, password, pqSigner) }
            }
        } catch (t: Throwable) {
            dest.delete()
            throw t
        }
    }

    fun decryptFile(
        src: File,
        dest: File,
        password: String,
        onPqSignature: ((PqBackupInfo) -> Unit)? = null
    ) {
        val parent = dest.parentFile ?: throw IllegalArgumentException("Destination has no parent")
        parent.mkdirs()
        val tmp = File(parent, dest.name + ".partial")
        try {
            if (tmp.exists()) tmp.delete()
            src.inputStream().use { input ->
                tmp.outputStream().use { output -> decrypt(input, output, password, onPqSignature) }
            }
            if (dest.exists() && !dest.delete()) {
                dest.delete()
            }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            tmp.delete()
            dest.delete()
            throw t
        }
    }

    /** v1 single-blob GCM — tests and leftover small backups only. */
    internal fun encryptV1(input: InputStream, output: OutputStream, password: String) {
        require(password.isNotEmpty()) { "Password required" }
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        output.write(MAGIC.toByteArray(Charsets.US_ASCII))
        output.write(salt)
        output.write(iv)
        val cipher = gcm(Cipher.ENCRYPT_MODE, deriveKey(password, salt), iv)
        val data = input.readBytes()
        output.write(cipher.doFinal(data))
    }

    private fun decryptV2(input: InputStream, output: OutputStream, password: String) {
        decryptChunks(input, output, password, null)
    }

    /**
     * v3 = the v2 chunk stream plus an ML-DSA-65 footer. The reader hashes
     * every byte it consumes (including the footer magic it mistook for an
     * IV), turns off the digest, then verifies the footer signature over the
     * captured digest. A v3 stream without a footer (e.g. truncated) still
     * restores — it just reports as unverified; a footer that fails
     * verification throws [PQTamperedBackupException] and restores nothing.
     */
    private fun decryptV3(
        input: InputStream,
        output: OutputStream,
        password: String,
        onPqSignature: ((PqBackupInfo) -> Unit)?
    ) {
        val digester = MessageDigest.getInstance("SHA-256")
        val info = decryptChunks(DigestInputStream(input, digester), output, password, digester)
        if (onPqSignature != null) {
            onPqSignature(info ?: PqBackupInfo(ByteArray(0), false))
        }
    }

    private fun decryptChunks(
        input: InputStream,
        output: OutputStream,
        password: String,
        footerDigest: MessageDigest?
    ): PqBackupInfo? {
        val salt = readExact(input, SALT_LEN)
        val chunkSize = readInt(input)
        if (chunkSize <= 0 || chunkSize > 8 * 1024 * 1024) {
            throw IllegalArgumentException("Invalid encrypted backup")
        }
        val key = deriveKey(password, salt)
        val maxPacked = chunkSize + 32
        while (true) {
            val first = input.read()
            if (first < 0) return null
            val iv = ByteArray(IV_LEN)
            iv[0] = first.toByte()
            val ivRest = readExact(input, IV_LEN - 1)
            System.arraycopy(ivRest, 0, iv, 1, IV_LEN - 1)
            if (footerDigest != null && iv.contentEquals(FOOTER_MAGIC_BYTES)) {
                // The footer body is NOT part of the signed digest — stop
                // hashing before reading it (v3 input is a DigestInputStream).
                (input as? DigestInputStream)?.on(false)
                return readFooterAndVerify(input, footerDigest)
            }
            val packedLen = readInt(input)
            if (packedLen < 16 || packedLen > maxPacked) {
                throw IllegalArgumentException("Truncated encrypted backup")
            }
            val packed = readExact(input, packedLen)
            val cipher = gcm(Cipher.DECRYPT_MODE, key, iv)
            val plain = try {
                cipher.doFinal(packed)
            } catch (e: AEADBadTagException) {
                throw WrongPasswordException()
            } catch (e: Exception) {
                throw unwrapAuth(e)
            }
            output.write(plain)
        }
    }

    /**
     * Parse and verify the ML-DSA-65 footer: FOOTER_MAGIC(12) | pubLen(2) |
     * pub | sigLen(2) | sig, with the signature covering the SHA-256 of
     * everything up to and including the footer magic. Any tampering is fatal.
     */
    private fun readFooterAndVerify(input: InputStream, digest: MessageDigest): PqBackupInfo {
        val pubLen = readShort(input)
        if (pubLen < 512 || pubLen > 8192) {
            throw PQTamperedBackupException("Malformed post-quantum footer")
        }
        val pub = readExact(input, pubLen)
        val sigLen = readShort(input)
        if (sigLen < 1024 || sigLen > 16384) {
            throw PQTamperedBackupException("Malformed post-quantum footer")
        }
        val sig = readExact(input, sigLen)
        if (!PQCrypto.dsaVerify(pub, digest.digest(), sig)) {
            throw PQTamperedBackupException(
                "Backup failed post-quantum signature verification (ML-DSA-65, FIPS 204)"
            )
        }
        return PqBackupInfo(pub, true)
    }

    /** Fresh 12-byte IV; v3 streams never emit one colliding with the footer magic. */
    private fun freshIv(pqFooter: Boolean): ByteArray {
        while (true) {
            val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
            if (!pqFooter || !iv.copyOfRange(0, 4).contentEquals(FOOTER_MAGIC_PREFIX)) {
                return iv
            }
        }
    }

    private fun decryptV1(input: InputStream, output: OutputStream, password: String) {
        val salt = readExact(input, SALT_LEN)
        val iv = readExact(input, IV_LEN)
        val cipher = gcm(Cipher.DECRYPT_MODE, deriveKey(password, salt), iv)
        try {
            CipherInputStream(input, cipher).use { wrapped ->
                wrapped.copyTo(output)
            }
        } catch (e: AEADBadTagException) {
            throw WrongPasswordException()
        } catch (e: OutOfMemoryError) {
            throw Exception(
                "This password-protected backup is too large to open. " +
                    "Create a new backup after updating the app."
            )
        } catch (e: java.io.IOException) {
            throw unwrapAuth(e)
        }
    }

    private fun unwrapAuth(e: Exception): Exception {
        var cause: Throwable? = e
        while (cause != null) {
            if (cause is AEADBadTagException || cause is WrongPasswordException) {
                return WrongPasswordException()
            }
            cause = cause.cause
        }
        return e
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_BITS)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(raw, "AES")
    }

    private fun gcm(mode: Int, key: SecretKeySpec, iv: ByteArray): Cipher {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher
    }

    private fun writeInt(output: OutputStream, value: Int) {
        output.write((value ushr 24) and 0xFF)
        output.write((value ushr 16) and 0xFF)
        output.write((value ushr 8) and 0xFF)
        output.write(value and 0xFF)
    }

    private fun writeShort(output: OutputStream, value: Int) {
        output.write((value ushr 8) and 0xFF)
        output.write(value and 0xFF)
    }

    private fun readShort(input: InputStream): Int {
        val b = readExact(input, 2)
        return ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
    }

    private fun readInt(input: InputStream): Int {
        val b = readExact(input, 4)
        return ((b[0].toInt() and 0xFF) shl 24) or
            ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or
            (b[3].toInt() and 0xFF)
    }

    private fun readExact(input: InputStream, n: Int): ByteArray {
        return readExactOrNull(input, n)
            ?: throw IllegalArgumentException("Truncated encrypted backup")
    }

    private fun readExactOrNull(input: InputStream, n: Int): ByteArray? {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) return null
            off += r
        }
        return buf
    }

    private fun readAtMost(input: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val r = input.read(buf, off, buf.size - off)
            if (r < 0) return off
            off += r
        }
        return off
    }
}
