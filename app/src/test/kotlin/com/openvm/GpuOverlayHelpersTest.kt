package com.openvm

import com.openvm.bootstrap.FREEDRENO_DRI_JAIL_GUEST
import com.openvm.bootstrap.findKgslDriHostFile
import com.openvm.bootstrap.hasSpaceForGpuOverlay
import com.openvm.bootstrap.prepareFreedrenoDriJail
import com.openvm.bootstrap.rootfsHasKgslDri
import com.openvm.bootstrap.writeMesaKgslMarker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.io.path.createTempDirectory

/**
 * GPU detection helpers ([rootfsHasKgslDri] and friends), the Freedreno DRI
 * jail layout, and the overlay disk-space gate.
 */
class GpuOverlayHelpersTest {

    @Test
    fun legacyFatKgslDriCountsAsAndroidReady() {
        val root = createTempDirectory("gpu-legacy").toFile()
        try {
            val dri = File(root, "usr/lib/aarch64-linux-gnu/dri").apply { mkdirs() }
            File(dri, "kgsl_dri.so").writeBytes(ByteArray(600_000) { 1 })
            assertTrue(rootfsHasKgslDri(root))
            val host = findKgslDriHostFile(root)
            assertNotNull(host)
            assertEquals("kgsl_dri.so", host!!.name)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun installMarkerWithFatLibgalliumCounts() {
        val root = createTempDirectory("gpu-marker").toFile()
        try {
            val lib = File(root, "usr/lib/aarch64-linux-gnu").apply { mkdirs() }
            val dri = File(lib, "dri").apply { mkdirs() }
            val stub = File(dri, "libdril_dri.so").apply { writeBytes(ByteArray(140_000) { 1 }) }
            Files.createSymbolicLink(File(dri, "kgsl_dri.so").toPath(), stub.toPath().fileName)
            // Marker alone (no libgallium yet) must not count.
            writeMesaKgslMarker(root)
            assertFalse(rootfsHasKgslDri(root))
            // …but marker + any fat libgallium (non-devel stock name) does.
            File(lib, "libgallium-24.2.6.so").writeBytes(ByteArray(11_000_000) { 2 })
            assertTrue(rootfsHasKgslDri(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun libdrilStubOnlyRootfsIsNotKgslReadyAndYieldsNoHostFile() {
        val root = createTempDirectory("gpu-stub").toFile()
        try {
            val dri = File(root, "usr/lib/aarch64-linux-gnu/dri").apply { mkdirs() }
            val stub = File(dri, "libdril_dri.so").apply { writeBytes(ByteArray(140_000) { 1 }) }
            Files.createSymbolicLink(File(dri, "kgsl_dri.so").toPath(), stub.toPath().fileName)
            // Stock Debian layout: stub symlink, no fat lfdevs libgallium.
            assertFalse(rootfsHasKgslDri(root))
            assertNull(findKgslDriHostFile(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun emptyRootfsIsNotKgslReady() {
        val root = createTempDirectory("gpu-empty-detect").toFile()
        try {
            assertFalse(rootfsHasKgslDri(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun markerFileCarriesMesaVersion() {
        val root = createTempDirectory("gpu-marker-file").toFile()
        try {
            val logs = mutableListOf<String>()
            writeMesaKgslMarker(root) { logs.add(it) }
            val marker = File(root, "var/lib/openvm/mesa_android_kgsl")
            assertTrue(marker.isFile)
            assertTrue(marker.readText().trim().isNotEmpty())
            assertTrue(logs.any { it.contains("mesa_android_kgsl") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun driJailHoldsKgslAndSwrastButNeverZink() {
        val root = createTempDirectory("gpu-jail").toFile()
        try {
            // lfdevs layout + system swrast for the fallback modules.
            val lib = File(root, "usr/lib/aarch64-linux-gnu").apply { mkdirs() }
            val dri = File(lib, "dri").apply { mkdirs() }
            val stub = File(dri, "libdril_dri.so").apply { writeBytes(ByteArray(140_000) { 1 }) }
            Files.createSymbolicLink(File(dri, "kgsl_dri.so").toPath(), stub.toPath().fileName)
            File(lib, "libgallium-26.2.0-devel.so").writeBytes(ByteArray(11_000_000) { 2 })
            File(dri, "swrast_dri.so").writeBytes(ByteArray(2_000) { 3 })

            // Stale jail content from a previous (buggy) run must be dropped.
            val jail = File(root, "usr/local/lib/openvm-dri").apply { mkdirs() }
            File(jail, "zink_dri.so").writeText("stale zink")
            File(jail, "kgsl_dri.so").writeText("stale")

            val logs = mutableListOf<String>()
            assertTrue(prepareFreedrenoDriJail(root) { logs.add(it) })

            assertEquals(FREEDRENO_DRI_JAIL_GUEST, "/usr/local/lib/openvm-dri")
            val kgsl = File(jail, "kgsl_dri.so")
            assertTrue(
                "jail must hold a kgsl_dri.so entry (symlink or copy)",
                kgsl.exists() || Files.isSymbolicLink(kgsl.toPath())
            )
            assertFalse("jail must never hold zink", File(jail, "zink_dri.so").exists())
            val swrast = File(jail, "swrast_dri.so")
            assertTrue(
                "jail must keep swrast fallback",
                swrast.exists() || Files.isSymbolicLink(swrast.toPath())
            )
            assertTrue(logs.any { it.contains("dri jail ready") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun driJailIsCleanNoOpWithoutKgsl() {
        val root = createTempDirectory("gpu-jail-none").toFile()
        try {
            val logs = mutableListOf<String>()
            assertFalse(prepareFreedrenoDriJail(root) { logs.add(it) })
            assertTrue(logs.any { it.contains("no kgsl_dri.so") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun overlaySpaceGateThresholds() {
        // 0 / negative = "unknown" per File.usableSpace — must not block.
        assertTrue(hasSpaceForGpuOverlay(0L))
        assertTrue(hasSpaceForGpuOverlay(-1L))
        assertFalse(hasSpaceForGpuOverlay(299_999_999L))
        assertTrue(hasSpaceForGpuOverlay(300_000_000L))
        assertTrue(hasSpaceForGpuOverlay(5_000_000_000L))
    }
}
