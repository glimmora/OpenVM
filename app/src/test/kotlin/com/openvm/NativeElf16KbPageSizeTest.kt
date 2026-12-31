package com.openvm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Android 15+ requires 64-bit JNI .so LOAD segments with ELF p_align
 * of at least 16 KB. This scans the arm64 prebuilts that ship.
 *
 * CI contract (see scripts/fetch-native-deps.sh / app/src/main/cpp/CMakeLists.txt):
 *  - an EMPTY jniLibs dir is a broken CI state: fail unless ALLOW_EMPTY_JNILIBS=1
 *    (escape hatch for local forks that build without the native pipeline);
 *  - when jniLibs is populated, the REQUIRED engines MUST be there:
 *    libproot.so, libprootloader.so, libtoybox.so
 *    (talloc is linked STATICALLY into libproot.so — a versioned
 *    libtalloc.so.2 can never be packaged by AGP, which is exactly how the
 *    v1.6.0 CANNOT LINK EXECUTABLE bug shipped);
 *  - OPTIONAL engines (libtawcroot.so, libpulseaudio_exec.so, libdbus-1.so,
 *    libapk.so, ...) are NOT asserted — the app degrades them gracefully.
 */
class NativeElf16KbPageSizeTest {

    @Test
    fun arm64JniLibsHave16KbLoadAlignment() {
        val dir = jniLibsArm64()
        val sos = dir.listFiles { f -> f.isFile && f.name.endsWith(".so") }?.sortedBy { it.name }
        if (sos.isNullOrEmpty()) {
            val allowEmpty = System.getenv("ALLOW_EMPTY_JNILIBS") == "1"
            assertTrue(
                "jniLibs/arm64-v8a has no .so files — the CI native pipeline " +
                    "(scripts/build-native-shims.sh + scripts/fetch-native-deps.sh + " +
                    "CMake ExternalProject proot) did not run. " +
                    "Set ALLOW_EMPTY_JNILIBS=1 to bypass for local fork builds.",
                allowEmpty,
            )
            return
        }

        // REQUIRED engines must be packaged whenever jniLibs is populated.
        val required = listOf("libproot.so", "libprootloader.so", "libtoybox.so")
        val present = sos.map { it.name }.toSet()
        val missingRequired = required.filterNot { it in present }
        assertTrue(
            "REQUIRED native engines missing from jniLibs/arm64-v8a: $missingRequired " +
                "(libtawcroot.so and other extras are optional)",
            missingRequired.isEmpty(),
        )

        val unaligned = mutableListOf<String>()
        for (so in sos) {
            val aligns = loadAligns(so) ?: continue
            if (aligns.any { it < PAGE_16K }) {
                unaligned += "${so.name} align=${aligns.joinToString { "0x${it.toString(16)}" }}"
            }
        }
        assertFalse(
            "libproroot*.so must not ship (removed engine)",
            sos.any { it.name == "libproroot.so" || it.name.startsWith("libproroot-") },
        )
        assertTrue(
            "64-bit JNI libs must be 16 KB ELF aligned:\n${unaligned.joinToString("\n")}",
            unaligned.isEmpty(),
        )
    }

    /** No-op guard: optional engines are never required (documented contract). */
    @Test
    fun optionalEnginesAreNotRequired() {
        val required = setOf("libproot.so", "libprootloader.so", "libtoybox.so")
        val optional = setOf(
            "libtawcroot.so",
            "libpulseaudio_exec.so",
            "libdbus-1.so",
            "libapk.so",
        )
        // The sets must stay disjoint — an engine is either REQUIRED (CI gate
        // scripts/verify-apk-native.sh hard-fails without it) or OPTIONAL
        // (app degrades gracefully without it), never both.
        assertTrue(required.intersect(optional).isEmpty())
        assertTrue(required.isNotEmpty() && optional.isNotEmpty())
    }

    private fun jniLibsArm64(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(
            File(cwd, "src/main/jniLibs/arm64-v8a"),
            File(cwd, "app/src/main/jniLibs/arm64-v8a"),
            File(cwd.parentFile, "app/src/main/jniLibs/arm64-v8a"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: File(cwd, "src/main/jniLibs/arm64-v8a")
    }

    private fun loadAligns(file: File): List<Long>? {
        val data = file.readBytes()
        if (data.size < 64) return null
        if (data[0] != 0x7f.toByte() || data[1] != 'E'.code.toByte() ||
            data[2] != 'L'.code.toByte() || data[3] != 'F'.code.toByte()
        ) {
            return null
        }
        if (data[4].toInt() != 2 || data[5].toInt() != 1) return null
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val phoff = buf.getLong(32)
        val phentsize = buf.getShort(54).toInt() and 0xffff
        val phnum = buf.getShort(56).toInt() and 0xffff
        val aligns = ArrayList<Long>()
        for (i in 0 until phnum) {
            val off = phoff + i.toLong() * phentsize
            if (off + 56 > data.size) break
            val pType = buf.getInt(off.toInt())
            if (pType != PT_LOAD) continue
            aligns += buf.getLong(off.toInt() + 48)
        }
        return aligns
    }

    companion object {
        private const val PT_LOAD = 1
        private const val PAGE_16K = 16384L
    }
}
