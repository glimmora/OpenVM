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
 * Libhybris bridge graceful degradation: the APK does not bundle the
 * `libhybris/arm64-v8a.tar` runtime tree (built separately per
 * assets/libhybris/SOURCE.txt). With the asset absent the installer must
 * degrade cleanly — no guest profile, no half-installed swap dirs — so the
 * Mesa/Turnip path keeps working.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LibhybrisInstallerAssetsTest {

    private fun ctx(): Context = RuntimeEnvironment.getApplication()

    private fun enableHybris(ctx: Context) {
        PreferenceManager.getDefaultSharedPreferences(ctx)
            .edit()
            .putBoolean("enableWaylandSupport", true)
            .commit()
        LibhybrisRuntime.setEnabled(ctx, true)
    }

    @Test
    fun missingAssetTarDegradesGracefully() {
        val ctx = ctx()
        enableHybris(ctx)
        val root = File(ctx.cacheDir, "hybris-missing-asset").apply {
            deleteRecursively()
            mkdirs()
        }
        File(root, "lib").mkdirs()
        File(root, "lib/ld-linux-aarch64.so.1").writeText("")
        File(root, "etc/profile.d").mkdirs()
        File(root, "etc/profile.d/zz-openvm-hybris.sh").writeText("stale\n")

        assertTrue(LibhybrisRuntime.isEnabled(ctx))
        assertTrue(LibhybrisRuntime.shouldApply(ctx, root))

        assertEquals("missing-asset", LibhybrisInstaller.prepare(ctx, root))
        // Old guest profile must be gone so Mesa env is not shadowed.
        assertFalse(File(root, "etc/profile.d/zz-openvm-hybris.sh").exists())
        assertFalse(LibhybrisInstaller.ensureExtracted(ctx))
        // No half-installed tree or swap dirs left in filesDir.
        assertFalse(File(ctx.filesDir, "libhybris.new").exists())
        val extracted = File(ctx.cacheDir, "libhybris-extract")
        if (extracted.exists()) {
            // Only an empty scratch dir may remain (wiped on next attempt).
            assertTrue(extracted.listFiles()?.isEmpty() == true)
        }
    }

    @Test
    fun prepareOffRemovesAnyLeftoverProfile() {
        val ctx = ctx()
        LibhybrisRuntime.setEnabled(ctx, false)
        PreferenceManager.getDefaultSharedPreferences(ctx)
            .edit()
            .putBoolean("enableWaylandSupport", false)
            .commit()
        val root = File(ctx.cacheDir, "hybris-off-asset").apply {
            deleteRecursively()
            mkdirs()
        }
        File(root, "etc/profile.d").mkdirs()
        File(root, "etc/profile.d/zz-openvm-hybris.sh").writeText("stale\n")
        assertEquals("off", LibhybrisInstaller.prepare(ctx, root))
        assertFalse(File(root, "etc/profile.d/zz-openvm-hybris.sh").exists())
    }

    @Test
    fun directoryBindsOnlyIncludeExistingHostDirs() {
        val ctx = ctx()
        val binds = LibhybrisRuntime.directoryBinds(ctx)
        assertTrue(
            "every returned bind must point at an existing host directory",
            binds.all { File(it.first).isDirectory }
        )
        // The hybris tree is not extracted (missing asset) → no hybris bind.
        assertFalse(binds.any { it.second == LibhybrisRuntime.GUEST_LIB_DIR })
    }

    @Test
    fun assetNameMatchesSourceTxtContract() {
        // assets/libhybris/SOURCE.txt documents: arm64-v8a.tar under libhybris/.
        assertEquals("libhybris/arm64-v8a.tar", LibhybrisRuntime.ASSET_TAR)
    }
}
