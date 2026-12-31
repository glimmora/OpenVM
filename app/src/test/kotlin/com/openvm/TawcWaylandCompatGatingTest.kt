package com.openvm

import android.content.Context
import androidx.preference.PreferenceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Feature-gating and guest-profile generation for the tawc Wayland compat
 * layer: default-off behavior, per-backend profile contents, and env extras
 * for the compositor process.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TawcWaylandCompatGatingTest {

    private fun ctx(): Context = RuntimeEnvironment.getApplication()

    private fun setWayland(enabled: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(ctx())
            .edit()
            .putBoolean("enableWaylandSupport", enabled)
            .commit()
    }

    private fun setBackend(backend: String?) {
        val editor = PreferenceManager.getDefaultSharedPreferences(ctx()).edit()
        if (backend == null) {
            editor.remove(TawcWaylandCompat.PREF_GRAPHICS_BACKEND)
        } else {
            editor.putString(TawcWaylandCompat.PREF_GRAPHICS_BACKEND, backend)
        }
        editor.commit()
    }

    private fun profileText(backend: String): String {
        setWayland(true)
        setBackend(backend)
        val root = File(ctx().filesDir, "tawc-gate-$backend").apply {
            deleteRecursively()
            mkdirs()
        }
        TawcWaylandCompat.installGuestProfile(root, ctx())
        val profile = File(root, "etc/profile.d/openvm-tawc-wayland.sh")
        assertTrue("profile must be written when gate is open ($backend)", profile.isFile)
        assertTrue(profile.canRead())
        return profile.readText()
    }

    // ── Default-off behavior ────────────────────────────────────────────────

    @Test
    fun waylandDefaultsToOffWithCleanPrefs() {
        PreferenceManager.getDefaultSharedPreferences(ctx()).edit().clear().commit()
        assertFalse(FeatureGates.isWaylandEnabled(ctx()))
        // Backend resolves to Mesa (never hybris) while the gate is closed.
        assertEquals(TawcWaylandCompat.GFX_MESA, TawcWaylandCompat.graphicsBackend(ctx()))
        // No env leaks into the compositor process while gated off.
        assertTrue(TawcWaylandCompat.compositorEnvExtras(ctx()).isEmpty())
    }

    @Test
    fun gateClosedSuppressesEnvExtrasEvenWithExplicitPrefs() {
        setWayland(false)
        setBackend(TawcWaylandCompat.GFX_HYBRIS)
        TawcWaylandCompat.setGtk3MenusWorkaroundEnabled(ctx(), true)
        assertTrue(TawcWaylandCompat.compositorEnvExtras(ctx()).isEmpty())
    }

    @Test
    fun gateClosedSkipsGuestProfileWrite() {
        setWayland(false)
        val root = File(ctx().filesDir, "tawc-gate-closed").apply {
            deleteRecursively()
            mkdirs()
        }
        TawcWaylandCompat.installGuestProfile(root, ctx())
        assertFalse(File(root, "etc/profile.d/openvm-tawc-wayland.sh").exists())
    }

    // ── Env extras for the compositor process ──────────────────────────────

    @Test
    fun envExtrasWhenGateOpenWithHybrisBackend() {
        setWayland(true)
        setBackend(TawcWaylandCompat.GFX_HYBRIS)
        val extras = TawcWaylandCompat.compositorEnvExtras(ctx())
        assertEquals("1", extras["OPENVM_TAWC_COMPAT"])
        assertEquals(TawcWaylandCompat.GFX_HYBRIS, extras["OPENVM_WAYLAND_GFX"])
        assertEquals("1", extras["OPENVM_GTK3_MENUS_WORKAROUND"]) // default on
        // libhybris additions
        assertEquals("1", extras["OPENVM_LIBHYBRIS"])
        assertEquals(
            File(ctx().filesDir, "libhybris").absolutePath,
            extras["OPENVM_HYBRIS_HOST"]
        )
    }

    @Test
    fun envExtrasWhenGateOpenWithCpuBackendOmitHybris() {
        setWayland(true)
        setBackend(TawcWaylandCompat.GFX_CPU)
        val extras = TawcWaylandCompat.compositorEnvExtras(ctx())
        assertEquals(TawcWaylandCompat.GFX_CPU, extras["OPENVM_WAYLAND_GFX"])
        assertFalse(extras.containsKey("OPENVM_LIBHYBRIS"))
    }

    @Test
    fun gtk3WorkaroundToggleReachesEnvExtras() {
        setWayland(true)
        setBackend(TawcWaylandCompat.GFX_MESA)
        TawcWaylandCompat.setGtk3MenusWorkaroundEnabled(ctx(), false)
        assertEquals("0", TawcWaylandCompat.compositorEnvExtras(ctx())["OPENVM_GTK3_MENUS_WORKAROUND"])
        TawcWaylandCompat.setGtk3MenusWorkaroundEnabled(ctx(), true)
        assertEquals("1", TawcWaylandCompat.compositorEnvExtras(ctx())["OPENVM_GTK3_MENUS_WORKAROUND"])
    }

    @Test
    fun bogusBackendPrefFallsBackToMesaAndSyncsLibhybrisPref() {
        setWayland(true)
        TawcWaylandCompat.setGraphicsBackend(ctx(), "bogus")
        assertEquals(TawcWaylandCompat.GFX_MESA, TawcWaylandCompat.graphicsBackend(ctx()))
        assertFalse(
            PreferenceManager.getDefaultSharedPreferences(ctx())
                .getBoolean(LibhybrisRuntime.PREF_ENABLED, true)
        )
        TawcWaylandCompat.setGraphicsBackend(ctx(), TawcWaylandCompat.GFX_HYBRIS)
        assertTrue(
            PreferenceManager.getDefaultSharedPreferences(ctx())
                .getBoolean(LibhybrisRuntime.PREF_ENABLED, false)
        )
    }

    // ── Guest profile contents per backend ─────────────────────────────────

    @Test
    fun cpuBackendProfileForcesSoftwareRendering() {
        val profile = profileText(TawcWaylandCompat.GFX_CPU)
        assertTrue(profile.contains("export OPENVM_WAYLAND_GFX=cpu"))
        assertTrue(profile.contains("export LIBGL_ALWAYS_SOFTWARE=1"))
        assertTrue(profile.contains("export GALLIUM_DRIVER=llvmpipe"))
        assertTrue(profile.contains("export MESA_LOADER_DRIVER_OVERRIDE=swrast"))
        assertTrue(profile.contains("unset HYBRIS_EGLPLATFORM"))
    }

    @Test
    fun hybrisBackendProfileSetsLibraryPathAndPlatform() {
        val profile = profileText(TawcWaylandCompat.GFX_HYBRIS)
        assertTrue(profile.contains("export OPENVM_WAYLAND_GFX=hybris"))
        assertTrue(
            profile.contains(
                "export LD_LIBRARY_PATH=\"/usr/lib/hybris/gl-shims:/usr/lib/hybris:\${LD_LIBRARY_PATH:-}\""
            )
        )
        assertTrue(profile.contains("export HYBRIS_EGLPLATFORM=\"\${HYBRIS_EGLPLATFORM:-wayland}\""))
        assertTrue(profile.contains("export EGL_PLATFORM=wayland"))
        // Graceful in-guest fallback when hybris libs are missing.
        assertTrue(profile.contains("hybris libs missing — falling back to Mesa"))
    }

    @Test
    fun mesaBackendProfileUnsetsHybrisPlatform() {
        val profile = profileText(TawcWaylandCompat.GFX_MESA)
        assertTrue(profile.contains("export OPENVM_WAYLAND_GFX=mesa"))
        // The runtime-selected branch for mesa unsets the hybris platform.
        assertTrue(profile.contains("unset HYBRIS_EGLPLATFORM"))
        // And routes unknown values to the mesa branch.
        assertTrue(profile.contains("mesa|*)"))
    }

    @Test
    fun profilePrefersWaylandToolkitsWithX11Fallback() {
        val profile = profileText(TawcWaylandCompat.GFX_MESA)
        assertTrue(profile.contains("export GDK_BACKEND=\"\${GDK_BACKEND:-wayland,x11}\""))
        assertTrue(profile.contains("export QT_QPA_PLATFORM=\"\${QT_QPA_PLATFORM:-wayland;xcb}\""))
        assertTrue(profile.contains("export SDL_VIDEODRIVER=\"\${SDL_VIDEODRIVER:-wayland,x11}\""))
        assertTrue(profile.contains("export XDG_SESSION_TYPE=wayland"))
    }

    @Test
    fun gtk3WorkaroundFlagIsBakedIntoProfile() {
        setWayland(true)
        setBackend(TawcWaylandCompat.GFX_MESA)
        TawcWaylandCompat.setGtk3MenusWorkaroundEnabled(ctx(), false)
        val root = File(ctx().filesDir, "tawc-gtk3-off").apply {
            deleteRecursively()
            mkdirs()
        }
        TawcWaylandCompat.installGuestProfile(root, ctx())
        val profile = File(root, "etc/profile.d/openvm-tawc-wayland.sh").readText()
        assertTrue(profile.contains("export OPENVM_GTK3_MENUS_WORKAROUND=0"))
    }

    @Test
    fun generatedProfileIsRunnableShell() {
        val profile = profileText(TawcWaylandCompat.GFX_HYBRIS)
        val out = File.createTempFile("openvm-tawc-wayland", ".sh")
        try {
            out.writeText(profile)
            val p = ProcessBuilder("sh", "-n", out.absolutePath).redirectErrorStream(true).start()
            val err = p.inputStream.bufferedReader().readText()
            assertTrue("profile syntax error:\n$err", p.waitFor() == 0)
        } finally {
            out.delete()
        }
    }
}
