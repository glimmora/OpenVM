package com.openvm.pq

import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

/**
 * Per-device post-quantum keyring, persisted under the app-private files dir
 * ("pq/" subdirectory). All three NIST standards are represented:
 *
 *  - ML-KEM-768   (FIPS 203) — seals guest credentials at rest (KEM-DEM)
 *  - ML-DSA-65    (FIPS 204) — signs environment backups (authenticity footer)
 *  - SLH-DSA-128s (FIPS 205) — self-certifies the keyring (tamper evidence)
 *
 * Key material is stored as raw encodings with deterministic seeds; the public
 * halves are always re-derived from the private halves, so a corrupted or
 * deleted .pub file heals itself on the next [ensureKeys] call and the pair can
 * never drift apart. Writes are atomic (temp file + rename). The keyring works
 * on any [File] directory so JVM unit tests exercise the exact same code path
 * as production (an Android Context just supplies filesDir).
 */
class PQKeyring(private val dir: File) {

    companion object {
        const val DIR_NAME = "pq"
        private const val KEM_SEED_FILE = "kem768.seed"
        private const val KEM_PUB_FILE = "kem768.pub"
        private const val DSA_SEED_FILE = "mldsa65.seed"
        private const val DSA_PUB_FILE = "mldsa65.pub"
        private const val SLH_KEY_FILE = "slhdsa128s.key"
        private const val SLH_PUB_FILE = "slhdsa128s.pub"
        private const val SLH_CERT_FILE = "keyring.cert"

        // One keyring instance per directory per process: [ensureKeys] is
        // @Synchronized on the instance, so sharing the instance serializes
        // first-use key generation across all callers (vault, backups, UI)
        // instead of letting two fresh instances race on the same files.
        private val instances = java.util.concurrent.ConcurrentHashMap<String, PQKeyring>()

        fun defaultDir(filesDir: File): File = File(filesDir, DIR_NAME)

        /** Process-wide keyring for [dir] (tests may still construct directly). */
        fun forDir(dir: File): PQKeyring =
            instances.computeIfAbsent(dir.absolutePath) { PQKeyring(dir) }
    }

    /** Public view of the keyring for status UI — never exposes secrets. */
    data class PublicKeyring(
        val kemPublicKey: ByteArray,
        val dsaPublicKey: ByteArray,
        val slhPublicKey: ByteArray,
        val keyringCertified: Boolean
    ) {
        /** Short human-readable fingerprint of the ML-KEM-768 public key. */
        fun fingerprint(): String = fingerprintOf(kemPublicKey)
    }

    private val cached = AtomicReference<PublicKeyring?>()

    /** Loads (creating on first use) the device keyring. Thread-safe. */
    @Synchronized
    fun ensureKeys(random: SecureRandom = SecureRandom()): PublicKeyring {
        cached.get()?.let { return it }

        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IllegalStateException("Cannot create PQ keyring directory ${dir.path}")
        }

        // --- FIPS 203: ML-KEM-768 (seeds are 64-byte d||z) ---
        val kemSeed = loadOrGenerate(
            File(dir, KEM_SEED_FILE),
            PQCrypto.MLKEM768_SEED_BYTES,
            random
        ) { PQCrypto.generateKemKeyPair(random).let { it.seed to it.publicKey } }
        val kemPub = PQCrypto.kemPublicKeyFromSeed(kemSeed)
        rewriteIfDifferent(File(dir, KEM_PUB_FILE), kemPub)

        // --- FIPS 204: ML-DSA-65 (32-byte seed) ---
        val dsaSeed = loadOrGenerate(
            File(dir, DSA_SEED_FILE),
            PQCrypto.MLDSA65_SEED_BYTES,
            random
        ) { PQCrypto.generateDsaKeyPair(random).let { it.seed to it.publicKey } }
        val dsaPub = PQCrypto.dsaPublicKeyFromSeed(dsaSeed)
        rewriteIfDifferent(File(dir, DSA_PUB_FILE), dsaPub)

        // --- FIPS 205: SLH-DSA-128s (full encoded private key) ---
        var slhGenerated = false
        val slhPriv = loadOrGenerate(
            File(dir, SLH_KEY_FILE),
            -1,
            random,
            onGenerate = { slhGenerated = true }
        ) { PQCrypto.generateSlhKeyPair(random).let { it.privateKey to it.publicKey } }
        val slhPub = PQCrypto.slhPublicKeyFromPrivate(slhPriv)
        rewriteIfDifferent(File(dir, SLH_PUB_FILE), slhPub)

        val certified = ensureKeyringCert(
            File(dir, SLH_CERT_FILE),
            kemPub,
            dsaPub,
            slhPriv,
            slhPub,
            forceReissue = slhGenerated
        )
        val keyring = PublicKeyring(kemPub, dsaPub, slhPub, certified)
        cached.set(keyring)
        return keyring
    }

    // ------------------------------------------------------------------
    // Guest-credential sealing (FIPS 203 KEM-DEM)
    // ------------------------------------------------------------------

    /**
     * Seal a secret to this device's ML-KEM-768 key and return it as a Base64
     * string safe for SharedPreferences storage.
     */
    fun sealToKeyring(
        plaintext: ByteArray,
        aad: ByteArray,
        random: SecureRandom = SecureRandom()
    ): String {
        val keys = ensureKeys(random)
        val sealed = PQCrypto.seal(plaintext, keys.kemPublicKey, aad, random)
        return Base64.getEncoder().encodeToString(sealed)
    }

    /**
     * Open a Base64 [sealed] string produced by [sealToKeyring]. Returns null
     * when the value is not a sealed blob (legacy plaintext is the caller's
     * business to interpret); throws [PQCrypto.PQCryptoException] on tampering.
     */
    fun openFromKeyring(sealed: String, aad: ByteArray): ByteArray? {
        val bytes = try {
            Base64.getDecoder().decode(sealed)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (!PQCrypto.isSealedBlob(bytes)) return null
        val kemSeed = readExact(File(dir, KEM_SEED_FILE), PQCrypto.MLKEM768_SEED_BYTES)
            ?: throw PQCrypto.PQCryptoException("PQ keyring is missing its ML-KEM-768 seed")
        return PQCrypto.unseal(bytes, kemSeed, aad)
    }

    /** True when [value] is a Base64 keyring-sealed blob. */
    fun isSealedString(value: String?): Boolean {
        if (value == null || value.length < 16) return false
        val bytes = try {
            Base64.getDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            return false
        }
        return PQCrypto.isSealedBlob(bytes)
    }

    // ------------------------------------------------------------------
    // Backup signing (FIPS 204)
    // ------------------------------------------------------------------

    /**
     * Sign [data] with the device ML-DSA-65 key. Returns the public key the
     * verifier needs together with the signature.
     */
    fun dsaSign(
        data: ByteArray,
        random: SecureRandom = SecureRandom()
    ): Pair<ByteArray, ByteArray> {
        ensureKeys(random)
        val seed = readExact(File(dir, DSA_SEED_FILE), PQCrypto.MLDSA65_SEED_BYTES)
            ?: throw PQCrypto.PQCryptoException("PQ keyring is missing its ML-DSA-65 seed")
        return Pair(PQCrypto.dsaPublicKeyFromSeed(seed), PQCrypto.dsaSign(seed, data))
    }

    // ------------------------------------------------------------------
    // Keyring self-certification (FIPS 205)
    // ------------------------------------------------------------------

    /**
     * The SLH-DSA-128s certificate signs the SHA-256 manifest of the ML-KEM and
     * ML-DSA public keys. If any key file is later tampered with, the recomputed
     * manifest no longer matches the certificate and the status UI reports the
     * keyring as untrusted.
     */
    private fun ensureKeyringCert(
        certFile: File,
        kemPub: ByteArray,
        dsaPub: ByteArray,
        slhPriv: ByteArray,
        slhPub: ByteArray,
        forceReissue: Boolean
    ): Boolean {
        val manifest = keyringManifest(kemPub, dsaPub)
        if (!forceReissue) {
            val existing = certFile.takeIf { it.isFile }?.readBytes()
            if (existing != null && existing.size > 2) {
                val sigLen = ((existing[0].toInt() and 0xFF) shl 8) or (existing[1].toInt() and 0xFF)
                if (existing.size == 2 + sigLen &&
                    PQCrypto.slhVerify(slhPub, manifest, existing.copyOfRange(2, existing.size))
                ) {
                    return true
                }
            }
        }
        val sig = PQCrypto.slhSign(slhPriv, manifest)
        atomicWrite(
            certFile,
            byteArrayOf(
                ((sig.size shr 8) and 0xFF).toByte(),
                (sig.size and 0xFF).toByte()
            ) + sig
        )
        return PQCrypto.slhVerify(slhPub, manifest, sig)
    }

    private fun keyringManifest(kemPub: ByteArray, dsaPub: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("openvm-pq-keyring-v1".toByteArray(Charsets.US_ASCII))
        digest.update(kemPub)
        digest.update(dsaPub)
        return digest.digest()
    }

    // ------------------------------------------------------------------
    // storage helpers
    // ------------------------------------------------------------------

    /**
     * Read the private material from [file] when present and of the expected
     * size, otherwise generate a fresh pair (persisting the private half and
     * returning both halves). Returns the private bytes.
     */
    private inline fun loadOrGenerate(
        file: File,
        expectedLen: Int,
        random: SecureRandom,
        onGenerate: () -> Unit = {},
        generate: () -> Pair<ByteArray, ByteArray>
    ): ByteArray {
        val existing = readExact(file, expectedLen)
        if (existing != null) return existing
        val (priv, _) = generate()
        onGenerate()
        atomicWrite(file, priv)
        return priv
    }

    private fun readExact(file: File, expectedLen: Int): ByteArray? {
        if (!file.isFile) return null
        val bytes = try {
            file.readBytes()
        } catch (_: Exception) {
            return null
        }
        if (expectedLen >= 0 && bytes.size != expectedLen) return null
        return bytes
    }

    private fun atomicWrite(file: File, data: ByteArray) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(file)) {
            file.writeBytes(data)
            tmp.delete()
        }
    }

    private fun rewriteIfDifferent(file: File, data: ByteArray) {
        val current = if (file.isFile) file.readBytes() else null
        if (current == null || !current.contentEquals(data)) {
            atomicWrite(file, data)
        }
    }
}

private fun fingerprintOf(publicKey: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(publicKey)
    return digest.take(8).joinToString(" ") { String.format(java.util.Locale.ROOT, "%02X", it) }
}
