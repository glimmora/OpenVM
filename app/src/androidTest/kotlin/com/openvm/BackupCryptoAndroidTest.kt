package com.openvm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class BackupCryptoAndroidTest {

    @Test
    fun roundtripEncryptionOnAndroidDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cacheDir = context.cacheDir
        val src = File(cacheDir, "test_android_src.tar.gz").apply { writeText("android-rootfs-content-payload") }
        val enc = File(cacheDir, "test_android_enc" + BackupCrypto.FILE_SUFFIX)
        val dest = File(cacheDir, "test_android_dest.tar.gz")

        try {
            BackupCrypto.encryptFile(src, enc, "test-password")
            assertTrue(enc.exists())
            assertTrue(enc.length() > src.length())
            assertTrue(BackupCrypto.isEncryptedFile(enc))
            assertTrue(BackupCrypto.isEncryptedName(enc.name))

            BackupCrypto.decryptFile(enc, dest, "test-password")
            assertTrue(dest.exists())
            assertEquals("android-rootfs-content-payload", dest.readText())
        } finally {
            src.delete()
            enc.delete()
            dest.delete()
        }
    }

    /**
     * The container-image catalog (repo-root manifest.json on GitHub) is a
     * PUBLIC, UNENCRYPTED catalog by design: schema 1, plain .tar.gz images,
     * no .plbk archives, no encrypted_url fields. An empty images list is
     * tolerated (the catalog may legitimately have no published release yet).
     *
     * On an instrumented run this needs network access; emulators normally
     * have it. If the fetch fails because the network is unreachable, SKIP
     * (JUnit Assume) instead of failing — only clear HTTP/JSON/schema errors
     * are treated as real failures.
     */
    @Test
    fun liveManifestIsPublicUnencryptedCatalogOnAndroid() {
        val manifest = try {
            ContainerImageCatalog.fetch()
        } catch (e: Exception) {
            if (isNetworkUnreachable(e)) {
                Assume.assumeTrue(
                    "Skipping live catalog check: network unreachable (${e.message})",
                    false
                )
                return
            }
            // HTTP status / JSON parse / schema errors must fail loudly.
            throw e
        }

        assertNotNull(manifest)
        assertEquals("Catalog schema must be 1 (public unencrypted catalog)", 1, manifest.schema)

        // images may legitimately be empty until the first release is published.
        for (img in manifest.images) {
            assertTrue("Image ${img.id} must have a filename", img.filename.isNotBlank())
            assertTrue("Image ${img.id} must have a URL", img.url.isNotBlank())
            assertTrue("Image ${img.id} must have a sha256", img.sha256.isNotBlank())

            assertFalse(
                "No legacy encrypted ${BackupCrypto.LEGACY_FILE_SUFFIX} archives in the public catalog: ${img.filename}",
                img.filename.endsWith(BackupCrypto.LEGACY_FILE_SUFFIX, ignoreCase = true)
            )
            assertFalse(
                "Image ${img.id} URL must not point at a ${BackupCrypto.LEGACY_FILE_SUFFIX} archive: ${img.url}",
                img.url.endsWith(BackupCrypto.LEGACY_FILE_SUFFIX, ignoreCase = true)
            )
            assertTrue(
                "Image ${img.id} must not expose encrypted_url in the public catalog",
                img.encryptedUrl.isNullOrBlank()
            )
            assertFalse(
                "Image ${img.id} must not claim an encrypted variant in the public catalog",
                img.hasEncryptedVariant
            )
        }
    }

    /** Heuristic: does this throwable look like "the device has no network"? */
    private fun isNetworkUnreachable(t: Throwable): Boolean {
        val chain = generateSequence(t) { it.cause }.joinToString("\n") { node ->
            node.toString() + ": " + (node.message ?: "")
        }
        val markers = listOf(
            "UnknownHostException",
            "Unable to resolve host",
            "Network is unreachable",
            "ConnectException",
            "Connection refused",
            "ECONNREFUSED",
            "SocketTimeoutException",
            "ETIMEDOUT",
            "timed out",
            "ECONNRESET",
            "Software caused connection abort"
        )
        return markers.any { chain.contains(it, ignoreCase = true) }
    }
}
