package com.openvm

import com.openvm.bootstrap.assertOverlayMembersSafe
import com.openvm.bootstrap.extractTarGz
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import kotlin.io.path.createTempDirectory

/**
 * Zip-slip guard for the network-downloaded Mesa/Turnip overlay tarballs:
 * [com.openvm.bootstrap.extractTarGz] must refuse archives whose members
 * escape the container rootfs, and must extract benign lfdevs layouts.
 *
 * Archives are hand-rolled (ustar) so no external tool is needed to build
 * them; extraction itself uses the real `tar` binary like production does
 * (same subprocess style as LaunchScriptSyntaxTest).
 */
class GpuOverlayTarSafetyTest {

    private class TarBuilder {
        private val out = ByteArrayOutputStream()

        private fun header(name: String, size: Long, typeflag: Char = '0'): ByteArray {
            val h = ByteArray(512)
            fun field(off: Int, len: Int, value: String) {
                val b = value.toByteArray(Charsets.US_ASCII)
                for (i in 0 until len) h[off + i] = if (i < b.size) b[i] else 0
            }
            field(0, 100, name)
            field(100, 8, "0000644\u0000")
            field(108, 8, "0000000\u0000")
            field(116, 8, "0000000\u0000")
            field(124, 12, "%011o\u0000".format(size))
            field(136, 12, "%011o\u0000".format(0L))
            // checksum field starts as spaces
            for (i in 148 until 156) h[i] = ' '.code.toByte()
            h[156] = typeflag.code.toByte()
            field(257, 6, "ustar\u0000")
            field(263, 2, "00")
            var sum = 0L
            for (b in h) sum += b.toInt() and 0xFF
            field(148, 8, "%06o".format(sum) + "\u0000 ")
            return h
        }

        fun regular(name: String, content: ByteArray) {
            out.write(header(name, content.size.toLong()))
            out.write(content)
            val pad = (512 - (content.size % 512)) % 512
            repeat(pad) { out.write(0) }
        }

        fun build(): ByteArray {
            out.write(ByteArray(1024))
            return out.toByteArray()
        }
    }

    /** Deterministic pseudo-random payload so gzip output stays > 1000 bytes. */
    private fun noisyBytes(size: Int): ByteArray {
        var x = 0x12345678L
        return ByteArray(size) {
            x = x * 1103515245L + 12345L
            ((x ushr 16) and 0xFF).toByte()
        }
    }

    private fun writeTarGz(dest: File, build: TarBuilder.() -> Unit) {
        val tar = TarBuilder().apply(build).build()
        GZIPOutputStream(dest.outputStream()).use { gz -> gz.write(tar) }
    }

    @Test
    fun extractRefusesDotDotTraversalMember() {
        val dir = createTempDirectory("gpu-tar-unsafe").toFile()
        try {
            val rootfs = File(dir, "rootfs").apply { mkdirs() }
            val outside = File(dir, "outside").apply { mkdirs() }
            val archive = File(dir, "overlay.tar.gz")
            writeTarGz(archive) {
                regular("usr/lib/aarch64-linux-gnu/dri/kgsl_dri.so", noisyBytes(4096))
                regular("../../outside/pwned.txt", "evil\n".toByteArray())
            }
            assertTrue("test archive must be large enough for extractTarGz", archive.length() >= 1000L)

            val ex = try {
                extractTarGz(archive, rootfs) { }
                null
            } catch (e: Exception) {
                e
            }
            assertNotNull("traversal tarball must be refused", ex)
            assertTrue(
                "refusal must name the unsafe member",
                ex!!.message.orEmpty().contains("unsafe member")
            )
            // Nothing escaped — neither outside the dest nor inside it.
            assertFalse(File(outside, "pwned.txt").exists())
            assertFalse(File(rootfs, "outside/pwned.txt").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun extractRefusesHostAbsoluteDataTarget() {
        val dir = createTempDirectory("gpu-tar-abs").toFile()
        try {
            val rootfs = File(dir, "rootfs").apply { mkdirs() }
            val archive = File(dir, "overlay.tar.gz")
            writeTarGz(archive) {
                regular("usr/lib/dri/kgsl_dri.so", noisyBytes(4096))
                // Name is safe but (on toybox -t listings) the link target is host data.
                regular("usr/lib/libEGL.so -> /data/data/com.openvm/shared_prefs/x.xml", ByteArray(0))
            }
            assertTrue(archive.length() >= 1000L)
            val ex = try {
                extractTarGz(archive, rootfs) { }
                null
            } catch (e: Exception) {
                e
            }
            // Either the listing guard or tar itself must reject it — never extract.
            assertNotNull(ex)
            assertFalse(File(rootfs, "usr/lib/libEGL.so").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun extractAllowsBenignLfdevsLayout() {
        val dir = createTempDirectory("gpu-tar-ok").toFile()
        try {
            val rootfs = File(dir, "rootfs").apply { mkdirs() }
            val archive = File(dir, "overlay.tar.gz")
            val kgsl = noisyBytes(8192)
            val icd = "{\"file_format_version\":\"1.0.0\"}\n".toByteArray()
            writeTarGz(archive) {
                regular("usr/lib/aarch64-linux-gnu/dri/kgsl_dri.so", kgsl)
                regular("usr/lib/aarch64-linux-gnu/libgallium-26.2.0-devel.so", noisyBytes(16_384))
                regular("usr/share/vulkan/icd.d/freedreno_icd.aarch64.json", icd)
            }
            assertTrue(archive.length() >= 1000L)

            extractTarGz(archive, rootfs) { }
            val outKgsl = File(rootfs, "usr/lib/aarch64-linux-gnu/dri/kgsl_dri.so")
            assertTrue(outKgsl.isFile)
            assertEquals(kgsl.size.toLong(), outKgsl.length())
            assertTrue(File(rootfs, "usr/share/vulkan/icd.d/freedreno_icd.aarch64.json").isFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun assertOverlayMembersSafeThrowsOnTraversalListingOnly() {
        val dir = createTempDirectory("gpu-tar-list").toFile()
        try {
            val archive = File(dir, "trav.tar.gz")
            writeTarGz(archive) {
                regular("ok.txt", noisyBytes(2048))
                regular("../escape.txt", ByteArray(0))
            }
            val ex = try {
                assertOverlayMembersSafe(archive)
                null
            } catch (e: Exception) {
                e
            }
            assertNotNull(ex)
        } finally {
            dir.deleteRecursively()
        }
    }
}
