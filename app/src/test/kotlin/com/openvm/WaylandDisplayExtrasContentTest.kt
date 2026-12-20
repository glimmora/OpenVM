package com.openvm

import com.openvm.bootstrap.writeWaylandDisplayExtras
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies the Wayland-only guest display extras written by
 * [com.openvm.bootstrap.writeWaylandDisplayExtras]: openvm/localdesktop toml,
 * the wlroots output helper (scale math), labwc configs, and conflict cleanup.
 */
class WaylandDisplayExtrasContentTest {

    private fun tempRoot(name: String): File =
        File(System.getProperty("java.io.tmpdir"), "ovm-wl-extras-$name").apply {
            deleteRecursively()
            mkdirs()
        }

    private fun write(root: File, username: String = "OpenVM", scalePct: Int = 100): File {
        val bin = File(root, "usr/local/bin").apply { mkdirs() }
        writeWaylandDisplayExtras(root, username, scalePct, bin)
        return bin
    }

    @Test
    fun writesRootUserTomlToBothConfigDirs() {
        val root = tempRoot("toml")
        write(root, username = "OpenVM")
        val expected = "[user]\nusername = \"root\"\n\n[command]\nlaunch = \"/usr/local/bin/openvm-launch\""
        val openvm = File(root, "etc/openvm/openvm.toml")
        val localdesktop = File(root, "etc/localdesktop/localdesktop.toml")
        assertTrue(openvm.isFile)
        assertTrue(localdesktop.isFile)
        assertTrue(openvm.readText().contains(expected))
        assertTrue(localdesktop.readText().contains(expected))
    }

    @Test
    fun wlrootsScaleFallbackMatchesScalePercent() {
        for ((pct, expected) in listOf(100 to "1.0", 150 to "1.5", 175 to "1.75", 200 to "2.0")) {
            val root = tempRoot("scale$pct")
            write(root, scalePct = pct)
            val script = File(root, "usr/local/bin/openvm-wlroots-output").readText()
            assertTrue(
                "scale $pct should map to $expected",
                script.contains("fallback_scale=\"$expected\"")
            )
        }
    }

    @Test
    fun wlrootsHelperGuardsWithLockAndModeValidation() {
        val root = tempRoot("wlroots")
        val bin = write(root)
        val helper = File(bin, "openvm-wlroots-output")
        assertTrue(helper.isFile)
        assertTrue("helper must be executable", helper.canExecute())
        val text = helper.readText()
        // Single-instance lock: exit while another helper holds the pid lock.
        assertTrue(text.contains("kill -0 \"\$old_pid\""))
        // Mode must look like WxH before it is applied.
        assertTrue(text.contains("*x*)"))
        // wlr-randr fallback chain: refresh-qualified custom mode first, scale-only last.
        assertTrue(text.contains("--custom-mode \"\${target_mode}@60Hz\""))
        assertTrue(text.contains("--custom-mode \"\$target_mode\""))
        assertTrue(text.contains("--mode \"\$target_mode\""))
        assertTrue(text.contains("--scale \"\$target_scale\""))
    }

    @Test
    fun labwcConfigsGoToTheSessionUserHome() {
        val root = tempRoot("named")
        write(root, username = "alice")
        val labwcDir = File(root, "home/alice/.config/xfce4/labwc")
        assertTrue(File(labwcDir, "rc.xml").isFile)
        assertTrue(File(labwcDir, "environment").isFile)
        assertTrue(File(labwcDir, "lock").isFile)
        assertTrue(File(labwcDir, "autostart").isFile)
        assertTrue(File(labwcDir, "autostart").canExecute())
        assertTrue(File(labwcDir, "rc.xml").readText().contains("<reuseOutputMode>yes</reuseOutputMode>"))
    }

    @Test
    fun rootSessionUserMapsToRootHome() {
        val root = tempRoot("rootuser")
        write(root, username = "root")
        assertTrue(File(root, "root/.config/xfce4/labwc/autostart").isFile)
        assertFalse(File(root, "home/root/.config/xfce4/labwc/autostart").exists())
    }

    @Test
    fun labwcEnvironmentExportsWaylandSessionAndPulse() {
        val root = tempRoot("env")
        write(root)
        val env = File(root, "home/OpenVM/.config/xfce4/labwc/environment").readText()
        assertTrue(env.contains("XDG_SESSION_TYPE=wayland"))
        assertTrue(env.contains("XDG_CURRENT_DESKTOP=XFCE"))
        assertTrue(env.contains("XCURSOR_THEME=Adwaita"))
        assertTrue(env.contains("XCURSOR_SIZE=12"))
        assertTrue(env.contains("GSETTINGS_BACKEND=keyfile"))
        assertTrue(env.contains("PULSE_SERVER=tcp:127.0.0.1:14713"))
    }

    @Test
    fun autostartStartsWlrootsHelperAndIncludesWaylandMonitorNames() {
        val root = tempRoot("autostart")
        write(root)
        val autostart = File(root, "home/OpenVM/.config/xfce4/labwc/autostart").readText()
        assertTrue(autostart.contains("/usr/local/bin/openvm-wlroots-output >/tmp/openvm-wlroots-output.log 2>&1 &"))
        assertTrue(autostart.contains("swaybg"))
        // Wayland monitor names must be covered for the xfconf wallpaper loop.
        assertTrue(autostart.contains("monitorWL-1"))
        assertTrue(autostart.contains("monitorXWAYLAND0"))
    }

    @Test
    fun removesConflictingStockLabwcAutostart() {
        val root = tempRoot("conflict")
        val conflicting = File(root, "home/OpenVM/.config/labwc/autostart")
        conflicting.parentFile?.mkdirs()
        conflicting.writeText("#!/bin/sh\nlabwc-mesa-thing &\n")
        write(root)
        assertFalse("stock labwc autostart must be deleted", conflicting.exists())
        assertTrue(File(root, "home/OpenVM/.config/xfce4/labwc/autostart").isFile)
    }

    @Test
    fun generatedShellScriptsAreValidSyntax() {
        val root = tempRoot("syntax")
        write(root)
        val scripts = listOf(
            File(root, "usr/local/bin/openvm-wlroots-output"),
            File(root, "home/OpenVM/.config/xfce4/labwc/autostart")
        )
        for (script in scripts) {
            val p = ProcessBuilder("sh", "-n", script.absolutePath).redirectErrorStream(true).start()
            val err = p.inputStream.bufferedReader().readText()
            assertTrue("syntax error in ${script.name}:\n$err", p.waitFor() == 0)
        }
    }
}
