package com.openvm.pq

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.AsymmetricCipherKeyPair
import org.bouncycastle.crypto.SecretWithEncapsulation
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAKeyPairGenerator
import org.bouncycastle.pqc.crypto.mldsa.MLDSAParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAPublicKeyParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSASigner
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor
import org.bouncycastle.pqc.crypto.mlkem.MLKEMGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyPairGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAKeyGenerationParameters
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAKeyPairGenerator
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAParameters
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAPrivateKeyParameters
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAPublicKeyParameters
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSASigner

/**
 * OpenVM post-quantum cryptography, built strictly on NIST-standardized algorithms
 * (Bouncy Castle 1.80 lightweight API — no JCE provider registration, so it is
 * safe on Android where the platform already owns the "BC" provider name):
 *
 *  - FIPS 203  ML-KEM-768   key encapsulation (Kyber)
 *  - FIPS 204  ML-DSA-65    digital signatures (Dilithium)
 *  - FIPS 205  SLH-DSA-128s hash-based signatures (SPHINCS+)
 *  - SP 800-56C HKDF-SHA256 + SP 800-38D AES-256-GCM as the DEM/KDF companions
 *
 * Everything here is JVM-pure and covered by PQCryptoTest; the algorithms run
 * through the exact Bouncy Castle classes the app ships. PQCryptoSelfTest gates
 * availability at runtime so an unexpected platform issue degrades gracefully
 * instead of crashing the app.
 *
 * Sealed-blob layout (versioned, binary):
 *   "OPQ1" | alg(1) | encapLen(2, BE) | encapsulation | iv(12) | GCM(ct|tag)
 * where the GCM AAD is the 7-byte header plus caller AAD, binding the header
 * and the context (e.g. container id) to the payload.
 */
object PQCrypto {

    const val SEALED_MAGIC = "OPQ1"
    const val SEALED_ALG_MLKEM768_AES256GCM = 1

    /** FIPS 203 ML-KEM-768: encapsulation ciphertext size in bytes. */
    const val MLKEM768_ENCAPSULATION_BYTES = 1088
    /** FIPS 203 ML-KEM-768: encoded public key size in bytes. */
    const val MLKEM768_PUBLIC_KEY_BYTES = 1184
    /** FIPS 203 ML-KEM-768: (d, z) seed pair used to rebuild the private key. */
    const val MLKEM768_SEED_BYTES = 64
    /** FIPS 203 ML-KEM-768: shared secret size in bytes (256-bit). */
    const val MLKEM768_SHARED_SECRET_BYTES = 32

    /** FIPS 204 ML-DSA-65: encoded public key size in bytes. */
    const val MLDSA65_PUBLIC_KEY_BYTES = 1952
    /** FIPS 204 ML-DSA-65: 32-byte seed rebuilds the full keypair deterministically. */
    const val MLDSA65_SEED_BYTES = 32

    private const val IV_LEN = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128
    private const val HDR_LEN = 4 + 1 + 2

    class PQCryptoException(message: String, cause: Throwable? = null) :
        Exception(message, cause)

    /** A freshly generated ML-KEM-768 keypair in portable encoded form. */
    data class KemKeyPair(val seed: ByteArray, val publicKey: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is KemKeyPair && seed.contentEquals(other.seed) &&
                publicKey.contentEquals(other.publicKey)

        override fun hashCode(): Int = 31 * seed.contentHashCode() + publicKey.contentHashCode()
    }

    /** A freshly generated ML-DSA-65 keypair in portable encoded form. */
    data class DsaKeyPair(val seed: ByteArray, val publicKey: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is DsaKeyPair && seed.contentEquals(other.seed) &&
                publicKey.contentEquals(other.publicKey)

        override fun hashCode(): Int = 31 * seed.contentHashCode() + publicKey.contentHashCode()
    }

    /** A freshly generated SLH-DSA-128s keypair (private key is the full encoding). */
    data class SlhKeyPair(val privateKey: ByteArray, val publicKey: ByteArray)

    // ------------------------------------------------------------------
    // FIPS 203 — ML-KEM-768
    // ------------------------------------------------------------------

    fun generateKemKeyPair(random: SecureRandom = SecureRandom()): KemKeyPair {
        val kpg = MLKEMKeyPairGenerator()
        kpg.init(MLKEMKeyGenerationParameters(random, MLKEMParameters.ml_kem_768))
        val kp: AsymmetricCipherKeyPair = kpg.generateKeyPair()
        val priv = kp.private as MLKEMPrivateKeyParameters
        val pub = kp.public as MLKEMPublicKeyParameters
        return KemKeyPair(priv.seed, pub.encoded)
    }

    /**
     * Encapsulate against [publicKey]. Returns the 32-byte shared secret and the
     * 1088-byte ciphertext that carries it.
     */
    fun kemEncapsulate(
        publicKey: ByteArray,
        random: SecureRandom = SecureRandom()
    ): Pair<ByteArray, ByteArray> {
        require(publicKey.size == MLKEM768_PUBLIC_KEY_BYTES) { "Bad ML-KEM-768 public key size" }
        val pub = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, publicKey)
        val enc: SecretWithEncapsulation = MLKEMGenerator(random).generateEncapsulated(pub)
        try {
            val secret = enc.secret
            val encapsulation = enc.encapsulation
            check(secret.size == MLKEM768_SHARED_SECRET_BYTES)
            check(encapsulation.size == MLKEM768_ENCAPSULATION_BYTES)
            return Pair(secret, encapsulation)
        } finally {
            runCatching { enc.destroy() }
        }
    }

    /**
     * Decapsulate [encapsulation] with the 64-byte ML-KEM-768 seed. Per FIPS 203
     * implicit rejection, a mismatched key/ciphertext pair still returns a
     * (wrong) secret instead of failing — integrity is enforced by the AES-GCM
     * tag in [unseal].
     */
    fun kemDecapsulate(seed: ByteArray, encapsulation: ByteArray): ByteArray {
        require(seed.size == MLKEM768_SEED_BYTES) { "Bad ML-KEM-768 seed size" }
        require(encapsulation.size == MLKEM768_ENCAPSULATION_BYTES) {
            "Bad ML-KEM-768 encapsulation size"
        }
        val priv = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, seed)
        return MLKEMExtractor(priv).extractSecret(encapsulation)
    }

    // ------------------------------------------------------------------
    // FIPS 204 — ML-DSA-65
    // ------------------------------------------------------------------

    fun generateDsaKeyPair(random: SecureRandom = SecureRandom()): DsaKeyPair {
        val kpg = MLDSAKeyPairGenerator()
        kpg.init(MLDSAKeyGenerationParameters(random, MLDSAParameters.ml_dsa_65))
        val kp: AsymmetricCipherKeyPair = kpg.generateKeyPair()
        val priv = kp.private as MLDSAPrivateKeyParameters
        val pub = kp.public as MLDSAPublicKeyParameters
        return DsaKeyPair(priv.seed, pub.encoded)
    }

    fun dsaSign(seed: ByteArray, message: ByteArray): ByteArray {
        require(seed.size == MLDSA65_SEED_BYTES) { "Bad ML-DSA-65 seed size" }
        val priv = MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_65, seed)
        val signer = MLDSASigner()
        signer.init(true, priv)
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun dsaVerify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != MLDSA65_PUBLIC_KEY_BYTES) return false
        return try {
            val pub = MLDSAPublicKeyParameters(MLDSAParameters.ml_dsa_65, publicKey)
            val verifier = MLDSASigner()
            verifier.init(false, pub)
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        } catch (_: Exception) {
            false
        }
    }

    /** Recompute the deterministic ML-KEM-768 public key from its 64-byte seed. */
    fun kemPublicKeyFromSeed(seed: ByteArray): ByteArray {
        require(seed.size == MLKEM768_SEED_BYTES) { "Bad ML-KEM-768 seed size" }
        val priv = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, seed)
        return priv.publicKeyParameters.encoded
    }

    /** Recompute the deterministic ML-DSA-65 public key from its 32-byte seed. */
    fun dsaPublicKeyFromSeed(seed: ByteArray): ByteArray {
        require(seed.size == MLDSA65_SEED_BYTES) { "Bad ML-DSA-65 seed size" }
        val priv = MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_65, seed)
        return priv.publicKeyParameters.encoded
    }

    // ------------------------------------------------------------------
    // FIPS 205 — SLH-DSA-128s
    // ------------------------------------------------------------------

    fun generateSlhKeyPair(random: SecureRandom = SecureRandom()): SlhKeyPair {
        val kpg = SLHDSAKeyPairGenerator()
        kpg.init(SLHDSAKeyGenerationParameters(random, SLHDSAParameters.sha2_128s))
        val kp: AsymmetricCipherKeyPair = kpg.generateKeyPair()
        val priv = kp.private as SLHDSAPrivateKeyParameters
        val pub = kp.public as SLHDSAPublicKeyParameters
        return SlhKeyPair(priv.encoded, pub.encoded)
    }

    fun slhSign(privateKey: ByteArray, message: ByteArray): ByteArray {
        val priv = SLHDSAPrivateKeyParameters(SLHDSAParameters.sha2_128s, privateKey)
        val signer = SLHDSASigner()
        signer.init(true, priv)
        return signer.generateSignature(message)
    }

    /** Recompute the SLH-DSA-128s public key from the full private-key encoding. */
    fun slhPublicKeyFromPrivate(privateKey: ByteArray): ByteArray {
        val priv = SLHDSAPrivateKeyParameters(SLHDSAParameters.sha2_128s, privateKey)
        return priv.encodedPublicKey
    }

    fun slhVerify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        return try {
            val pub = SLHDSAPublicKeyParameters(SLHDSAParameters.sha2_128s, publicKey)
            val verifier = SLHDSASigner()
            verifier.init(false, pub)
            verifier.verifySignature(message, signature)
        } catch (_: Exception) {
            false
        }
    }

    // ------------------------------------------------------------------
    // KEM-DEM sealing: ML-KEM-768 + HKDF-SHA256 + AES-256-GCM
    // ------------------------------------------------------------------

    /**
     * Seal [plaintext] to the recipient's ML-KEM-768 public key. [aad] is
     * additional authenticated data (e.g. the container id the blob belongs to).
     */
    fun seal(
        plaintext: ByteArray,
        publicKey: ByteArray,
        aad: ByteArray = ByteArray(0),
        random: SecureRandom = SecureRandom()
    ): ByteArray {
        val (secret, encapsulation) = kemEncapsulate(publicKey, random)
        val aesKey = hkdf(secret, salt = SEALED_MAGIC.toByteArray(), info = demInfo())
        val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
        val header = ByteArray(HDR_LEN).also {
            SEALED_MAGIC.toByteArray(Charsets.US_ASCII).copyInto(it, 0)
            it[4] = SEALED_ALG_MLKEM768_AES256GCM.toByte()
            it[5] = ((encapsulation.size ushr 8) and 0xFF).toByte()
            it[6] = (encapsulation.size and 0xFF).toByte()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(aesKey, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv)
        )
        cipher.updateAAD(header)
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)
        return header + encapsulation + iv + ct
    }

    /**
     * Open a blob produced by [seal] with the recipient's 64-byte ML-KEM-768
     * seed. Throws [PQCryptoException] on any tampering: FIPS 203 implicit
     * rejection turns a wrong key or doctored ciphertext into a wrong shared
     * secret, so the AES-256-GCM tag is the sole and sufficient integrity gate.
     */
    fun unseal(sealed: ByteArray, seed: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        if (sealed.size < HDR_LEN + MLKEM768_ENCAPSULATION_BYTES + IV_LEN + GCM_TAG_BITS / 8) {
            throw PQCryptoException("Sealed blob too short")
        }
        val magic = sealed.copyOfRange(0, 4).decodeToString()
        if (magic != SEALED_MAGIC) throw PQCryptoException("Not an OpenVM sealed blob")
        if (sealed[4].toInt() != SEALED_ALG_MLKEM768_AES256GCM) {
            throw PQCryptoException("Unsupported sealed-blob algorithm ${sealed[4]}")
        }
        val encapLen = ((sealed[5].toInt() and 0xFF) shl 8) or (sealed[6].toInt() and 0xFF)
        if (encapLen != MLKEM768_ENCAPSULATION_BYTES) {
            throw PQCryptoException("Bad encapsulation length")
        }
        var off = HDR_LEN
        val encapsulation = sealed.copyOfRange(off, off + encapLen)
        off += encapLen
        val iv = sealed.copyOfRange(off, off + IV_LEN)
        off += IV_LEN
        val ct = sealed.copyOfRange(off, sealed.size)
        val secret = kemDecapsulate(seed, encapsulation)
        val aesKey = hkdf(secret, salt = SEALED_MAGIC.toByteArray(), info = demInfo())
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(aesKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(sealed.copyOfRange(0, HDR_LEN))
            cipher.updateAAD(aad)
            cipher.doFinal(ct)
        } catch (e: AEADBadTagException) {
            throw PQCryptoException("Sealed blob integrity check failed", e)
        } catch (e: Exception) {
            throw PQCryptoException("Sealed blob could not be opened", e)
        }
    }

    fun isSealedBlob(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes.copyOfRange(0, 4).decodeToString() == SEALED_MAGIC

    // ------------------------------------------------------------------
    // KDF
    // ------------------------------------------------------------------

    /** HKDF-SHA256 (SP 800-56C) producing a 256-bit key. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(KEY_BITS / 8)
        hkdf.generateBytes(out, 0, out.size)
        return out
    }

    private fun demInfo(): ByteArray =
        "openvm-mlkem768-hkdfsha256-aes256gcm".toByteArray(Charsets.US_ASCII)
}
