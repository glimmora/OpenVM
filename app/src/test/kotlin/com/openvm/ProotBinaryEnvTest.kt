package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Host env construction + engine resolution for [ProotBinary]:
 *  - classic runtime must export LD_LIBRARY_PATH / PROOT_LOADER / PROOT_TMP_DIR
 *    (the contract documented in NATIVE_ENGINES.md "proot runtime notes");
 *  - tawcroot runtime must wipe the inherited Android env and never leak
 *    LD_LIBRARY_PATH / PROOT_* into the guest ELF loader;
 *  - tawcroot selection falls back to classic when libtawcroot.so is absent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ProotBinaryEnvTest {

    private lateinit var ctx: android.content.Context
    private lateinit var nativeDir: File

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear().commit()
        // Robolectric often reports a null nativeLibraryDir — pin a writable fake.
        nativeDir = File(ctx.filesDir, "pbe-native").apply {
            deleteRecursively()
            mkdirs()
        }
        ctx.applicationInfo.nativeLibraryDir = nativeDir.absolutePath
    }

    private fun stageEngine(name: String) {
        File(nativeDir, name).writeBytes(ByteArray(8) { it.toByte() })
    }

    @Test
    fun applyHostEnvClassicExportsLoaderAndTallocPath() {
        val runtime = ProotBinary.classic(ctx)
        val env = mutableMapOf(
            "LD_LIBRARY_PATH" to "/android/system/lib64",
            "PROROOT_TMP_DIR" to "/stale"
        )
        ProotBinary.applyHostEnv(env, ctx, runtime)
        assertEquals(nativeDir.absolutePath, env["LD_LIBRARY_PATH"])
        assertEquals(
            File(nativeDir, "libprootloader.so").absolutePath,
            env["PROOT_LOADER"],
        )
        assertEquals(ctx.cacheDir.absolutePath, env["PROOT_TMP_DIR"])
        // Legacy ProRoot var must never survive a classic session either.
        assertNull(env["PROROOT_TMP_DIR"])
    }

    @Test
    fun applyHostEnvTawcrootStripsLoaderVars() {
        val runtime = ProotBinary.tawcrootOrNull(ctx)
        assertNull("precondition: no libtawcroot.so staged", runtime)
        stageEngine("libtawcroot.so")
        val tawc = ProotBinary.tawcrootOrNull(ctx)
        assertNotNull(tawc)
        val env = mutableMapOf(
            "LD_LIBRARY_PATH" to "/android/system/lib64",
            "LD_PRELOAD" to "libnasty.so",
            "PROOT_LOADER" to "/stale/loader",
            "PROOT_TMP_DIR" to "/stale/tmp",
            "PROROOT_TMP_DIR" to "/stale2",
            "HOME" to "/data/home"
        )
        ProotBinary.applyHostEnv(env, ctx, tawc!!)
        assertNull("tawcroot is static — no host linker path", env["LD_LIBRARY_PATH"])
        assertNull(env["LD_PRELOAD"])
        assertNull(env["PROOT_LOADER"])
        assertNull(env["PROOT_TMP_DIR"])
        assertNull(env["PROROOT_TMP_DIR"])
        // Unrelated vars are untouched by applyHostEnv (the full wipe happens
        // only in configureProcessBuilderEnv).
        assertEquals("/data/home", env["HOME"])
    }

    @Test
    fun configureProcessBuilderEnvTawcrootWipesAndroidInheritance() {
        stageEngine("libtawcroot.so")
        val tawc = ProotBinary.tawcrootOrNull(ctx)!!
        val env = mutableMapOf(
            "ANDROID_DATA" to "/data",
            "ANDROID_ROOT" to "/system",
            "LD_LIBRARY_PATH" to "/android/system/lib64",
            "CLASSPATH" to "/system/framework/xyz",
            "PATH" to "/system/bin"
        )
        ProotBinary.configureProcessBuilderEnv(env, ctx, tawc)
        assertEquals(
            "tawcroot must keep only a host TMPDIR",
            mapOf("TMPDIR" to ctx.cacheDir.absolutePath),
            env,
        )
    }

    @Test
    fun configureProcessBuilderEnvClassicKeepsInheritedPlusProotVars() {
        val runtime = ProotBinary.classic(ctx)
        val env = mutableMapOf(
            "ANDROID_DATA" to "/data",
            "PATH" to "/system/bin"
        )
        ProotBinary.configureProcessBuilderEnv(env, ctx, runtime)
        assertEquals("/data", env["ANDROID_DATA"])
        assertEquals("/system/bin", env["PATH"])
        assertEquals(nativeDir.absolutePath, env["LD_LIBRARY_PATH"])
        assertNotNull(env["PROOT_LOADER"])
        assertNotNull(env["PROOT_TMP_DIR"])
    }

    @Test
    fun hostEnvPairsForClassicMatchTheProotContract() {
        val pairs = ProotBinary.hostEnvPairs(ctx, ProotBinary.classic(ctx))
        val asMap = pairs.associate {
            it.substringBefore('=') to it.substringAfter('=')
        }
        assertEquals(nativeDir.absolutePath, asMap["LD_LIBRARY_PATH"])
        assertEquals(
            File(nativeDir, "libprootloader.so").absolutePath,
            asMap["PROOT_LOADER"],
        )
        assertEquals(ctx.cacheDir.absolutePath, asMap["PROOT_TMP_DIR"])
    }

    @Test
    fun tawcrootModeFallsBackToClassicWhenBinaryMissing() {
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).edit()
            .putString(ProotBinary.PREF_RUNTIME_MODE, "tawcroot")
            .commit()
        assertFalse(ProotBinary.isTawcrootBinaryPresent(ctx))
        val runtime = ProotBinary.resolve(ctx, ProotBinary.Purpose.TERMINAL)
        assertEquals(ProotBinary.Engine.CLASSIC, runtime.engine)
        assertFalse(runtime.useTawcroot)
        // Mode is preserved on the resolved runtime (still labeled tawcroot mode).
        assertEquals(ProotBinary.Mode.TAWCROOT, runtime.mode)
        assertEquals(
            File(nativeDir, "libproot.so").absolutePath,
            runtime.launcherPath,
        )
    }

    @Test
    fun tawcrootModeResolvesTawcrootWhenBinaryPresent() {
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).edit()
            .putString(ProotBinary.PREF_RUNTIME_MODE, "tawcroot")
            .commit()
        stageEngine("libtawcroot.so")
        assertTrue(ProotBinary.isTawcrootBinaryPresent(ctx))
        val runtime = ProotBinary.resolve(ctx, ProotBinary.Purpose.DESKTOP)
        assertEquals(ProotBinary.Engine.TAWCROOT, runtime.engine)
        assertTrue(runtime.useTawcroot)
        assertNull("tawcroot is static ET_EXEC — no proot loader", runtime.loaderPath)
        assertEquals(
            File(nativeDir, "libtawcroot.so").absolutePath,
            runtime.launcherPath,
        )
    }

    @Test
    fun classicModeIgnoresStagedTawcrootBinary() {
        stageEngine("libtawcroot.so")
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).edit()
            .putString(ProotBinary.PREF_RUNTIME_MODE, "classic")
            .commit()
        val runtime = ProotBinary.resolve(ctx)
        assertEquals(ProotBinary.Engine.CLASSIC, runtime.engine)
        assertEquals(
            File(nativeDir, "libproot.so").absolutePath,
            runtime.launcherPath,
        )
    }

    @Test
    fun tawcrootOrNullIsNullWithoutBinaryAndNonNullWithIt() {
        assertNull(ProotBinary.tawcrootOrNull(ctx))
        stageEngine("libtawcroot.so")
        val runtime = ProotBinary.tawcrootOrNull(ctx, purpose = ProotBinary.Purpose.SETUP)
        assertNotNull(runtime)
        assertEquals(ProotBinary.Purpose.SETUP, runtime!!.purpose)
        assertEquals(ProotBinary.Mode.TAWCROOT, runtime.mode)
    }

    @Test
    fun setModeKeepsLegacyProrootToggleDisabled() {
        ProotBinary.setMode(ctx, ProotBinary.Mode.TAWCROOT_HYBRID)
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx)
        assertEquals("tawcroot_hybrid", prefs.getString(ProotBinary.PREF_RUNTIME_MODE, null))
        // Older readers keying on the boolean must not see ProRoot re-enabled.
        assertFalse(prefs.getBoolean(ProotBinary.PREF_ENABLE_PROROOT, true))
    }

    @Test
    fun withGuestWorkingDirHandlesBlankAndEmptyArgv() {
        val argv = listOf("/bin/bash", "-l")
        assertEquals(argv, ProotBinary.withGuestWorkingDir("  ", argv))
        assertEquals(argv, ProotBinary.withGuestWorkingDir("/", argv))
        // Empty guest argv must not be wrapped (nothing to exec after the cd).
        assertEquals(emptyList<String>(), ProotBinary.withGuestWorkingDir("/home/u", emptyList()))
    }

    @Test
    fun withGuestWorkingDirWrapperIsPortablePosixSh() {
        val wrapped = ProotBinary.withGuestWorkingDir("/home/openvm", listOf("/usr/bin/env", "htop"))
        assertEquals(
            listOf(
                "/bin/sh",
                "-c",
                "cd \"\$1\" || exit 1; shift; exec \"\$@\"",
                "pl-cwd",
                "/home/openvm",
                "/usr/bin/env",
                "htop",
            ),
            wrapped,
        )
    }

    @Test
    fun engineLabelsCoverEveryEngine() {
        for (engine in ProotBinary.Engine.entries) {
            assertTrue(ProotBinary.engineLabel(engine).isNotBlank())
        }
    }
}
