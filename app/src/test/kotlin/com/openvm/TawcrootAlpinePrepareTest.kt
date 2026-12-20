package com.openvm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * TawcrootAlpineSupport.prepareAlpineForTawcroot gating:
 * staging runs only for tawcroot runtimes AND Alpine rootfs AND a present
 * host libapk.so; classic proot binds libapk.so instead (BootstrapGuiSetup).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TawcrootAlpinePrepareTest {

    private lateinit var ctx: android.content.Context
    private lateinit var nativeDir: File

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear().commit()
        nativeDir = File(ctx.filesDir, "alpine-prepare-native").apply {
            deleteRecursively()
            mkdirs()
        }
        ctx.applicationInfo.nativeLibraryDir = nativeDir.absolutePath
    }

    private fun stageTawcrootEngine() {
        File(nativeDir, "libtawcroot.so").writeBytes(ByteArray(8) { it.toByte() })
    }

    private fun stageHostApk(bytes: Int = 32) {
        File(nativeDir, "libapk.so").writeBytes(ByteArray(bytes) { it.toByte() })
    }

    private fun enableTawcrootMode() {
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).edit()
            .putString(ProotBinary.PREF_RUNTIME_MODE, "tawcroot")
            .commit()
    }

    private fun alpineRootfs(): File = File(ctx.filesDir, "alpine-rootfs").apply {
        deleteRecursively()
        mkdirs()
        File(this, "etc").mkdirs()
        File(this, "etc/alpine-release").writeText("3.21.0\n")
    }

    @Test
    fun classicRuntimeNeverStagesEvenForAlpine() {
        stageHostApk()
        val rootfs = alpineRootfs()
        assertFalse(TawcrootAlpineSupport.prepareAlpineForTawcroot(ctx, rootfs))
        assertFalse(File(rootfs, "sbin/apk.static").exists())
    }

    @Test
    fun tawcrootRuntimeWithoutEngineBinaryFallsBackToClassic() {
        enableTawcrootMode()
        stageHostApk()
        // libtawcroot.so absent → resolve() → classic → no staging.
        assertFalse(TawcrootAlpineSupport.prepareAlpineForTawcroot(ctx, alpineRootfs()))
    }

    @Test
    fun tawcrootRuntimeWithoutHostApkCannotStage() {
        enableTawcrootMode()
        stageTawcrootEngine()
        val rootfs = alpineRootfs()
        assertFalse(TawcrootAlpineSupport.prepareAlpineForTawcroot(ctx, rootfs))
        assertFalse(File(rootfs, "sbin/apk.static").exists())
    }

    @Test
    fun tawcrootRuntimeStagesApkStaticForAlpineOnly() {
        enableTawcrootMode()
        stageTawcrootEngine()
        stageHostApk()

        val alpine = alpineRootfs()
        assertTrue(TawcrootAlpineSupport.prepareAlpineForTawcroot(ctx, alpine))
        assertTrue(File(alpine, "sbin/apk.static").isFile)
        assertTrue(File(alpine, "sbin/apk").isFile)

        val debian = File(ctx.filesDir, "debian-rootfs").apply {
            deleteRecursively()
            mkdirs()
            File(this, "etc").mkdirs()
            File(this, "etc/os-release").writeText("ID=debian\n")
        }
        assertFalse(TawcrootAlpineSupport.prepareAlpineForTawcroot(ctx, debian))
        assertFalse(File(debian, "sbin/apk.static").exists())
    }

    @Test
    fun alpineDetectionCoversMarkerFilesAndOsRelease() {
        val root = File(ctx.filesDir, "alpine-detect-more").apply {
            deleteRecursively()
            mkdirs()
        }
        assertFalse(TawcrootAlpineSupport.isAlpineRootfs(root))

        File(root, "etc").mkdirs()
        // etc/apk/world needs its parent directory before writeText can open it.
        File(root, "etc/apk").mkdirs()
        File(root, "etc/apk/world").writeText("alpine-baselayout\n")
        assertTrue(TawcrootAlpineSupport.isAlpineRootfs(root))

        File(root, "etc/apk").deleteRecursively()
        assertFalse(TawcrootAlpineSupport.isAlpineRootfs(root))

        File(root, "etc/os-release").writeText("NAME=\"Alpine Linux\"\nID=alpine\n")
        assertTrue(TawcrootAlpineSupport.isAlpineRootfs(root))
    }

    @Test
    fun apkShimExecsTheStaticBinary() {
        val root = alpineRootfs()
        stageHostApk()
        assertNotNull(TawcrootAlpineSupport.stageApkStatic(ctx, root))
        val shim = File(root, "sbin/apk")
        val body = shim.readText()
        assertTrue(body.startsWith("#!/bin/sh"))
        assertTrue(body.contains("exec /sbin/apk.static \"\$@\""))
        assertTrue(shim.canExecute() || shim.setExecutable(true, false))
    }
}
