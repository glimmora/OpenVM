package com.openvm

import com.openvm.bootstrap.buildWaylandSessionScript
import com.openvm.bootstrap.writeWaylandDisplayExtras
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WaylandThemeSyncTest {

    @Test
    fun sessionScriptDoesNotFallbackEmptyIconToOpenVM() {
        val script = buildWaylandSessionScript("startxfce4")
        assertFalse(script.contains("gtk-icon-theme-name=\${ICON:-OpenVM}"))
        assertFalse(script.contains("gtk-icon-theme-name=${'$'}{ICON:-OpenVM}"))
        assertTrue(script.contains("[ -n ") && script.contains("gtk-icon-theme-name="))
        assertTrue(script.contains("LAST_KEY"))
    }

    @Test
    fun sessionScriptParses() {
        val out = File("/tmp/openvm-wayland-session.sh")
        out.writeText(buildWaylandSessionScript("startxfce4"))
        val p = ProcessBuilder("sh", "-n", out.absolutePath).redirectErrorStream(true).start()
        val err = p.inputStream.bufferedReader().readText()
        assertTrue("syntax error:\n$err", p.waitFor() == 0)
    }

    @Test
    fun labwcAutostartDoesNotRestartPanel() {
        val root = File("/tmp/ovm-wayland-theme-sync").apply {
            deleteRecursively()
            mkdirs()
        }
        val bin = File(root, "usr/local/bin").apply { mkdirs() }
        writeWaylandDisplayExtras(root, "OpenVM", 100, bin)
        val autostart = File(root, "home/OpenVM/.config/xfce4/labwc/autostart")
        assertTrue(autostart.isFile)
        val text = autostart.readText()
        assertFalse(text.contains("xfce4-panel --restart"))
        assertFalse(text.contains("xfsettingsd --replace"))
        assertFalse(text.contains("xfdesktop --reload"))
        assertFalse(text.contains("ICON:-OpenVM"))
        assertTrue(text.contains("LAST_KEY"))
        val p = ProcessBuilder("sh", "-n", autostart.absolutePath).redirectErrorStream(true).start()
        val err = p.inputStream.bufferedReader().readText()
        assertTrue("autostart syntax:\n$err", p.waitFor() == 0)
    }
}
