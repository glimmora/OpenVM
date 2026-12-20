package com.openvm

import com.openvm.bootstrap.buildWaylandSessionScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Content assertions for the generated guest Wayland session script
 * (/usr/local/bin/openvm-wayland-session): env exports, XWayland socket
 * discovery, start-command embedding, and session exit-code propagation.
 */
class WaylandSessionScriptContentTest {

    private val realStartCmds = listOf(
        "startxfce4",
        "startxfce4 --wayland",
        "Hyprland",
        "startplasma-wayland",
        "startplasma-x11",
        "lxqt-session",
        "mate-session",
        "gnome-session --disable-acceleration-check",
        "openbox-session",
        "/usr/local/bin/openvm-xfce-session"
    )

    @Test
    fun startsWithShebangAndNoLeadingIndent() {
        val script = buildWaylandSessionScript("startxfce4")
        assertTrue(script.startsWith("#!/bin/sh\n"))
        assertFalse(script.startsWith(" #"))
    }

    @Test
    fun waylandEnvExportsUseSafeDefaults() {
        val script = buildWaylandSessionScript("startxfce4")
        // WAYLAND_DISPLAY must default to wayland-0 and never clobber a preset value.
        assertTrue(
            "missing WAYLAND_DISPLAY default",
            script.contains("export WAYLAND_DISPLAY=\"\${WAYLAND_DISPLAY:-wayland-0}\"")
        )
        assertTrue(script.contains("export XDG_SESSION_TYPE=wayland"))
        // Toolkit backends prefer native Wayland with X11/XWayland fallback.
        assertTrue(script.contains("export GDK_BACKEND=\"\${GDK_BACKEND:-wayland,x11}\""))
        assertTrue(script.contains("export QT_QPA_PLATFORM=\"\${QT_QPA_PLATFORM:-wayland;xcb}\""))
        assertTrue(script.contains("export SDL_VIDEODRIVER=\"\${SDL_VIDEODRIVER:-wayland,x11}\""))
        assertTrue(script.contains("export XCURSOR_THEME=Adwaita"))
        assertTrue(script.contains("export XCURSOR_SIZE=12"))
    }

    @Test
    fun detectsXwaylandSocketWithFallbackDisplay() {
        val script = buildWaylandSessionScript("startxfce4")
        // Polls the concrete sockets under /tmp/.X11-unix for displays 0..5.
        assertTrue(script.contains("for _n in 0 1 2 3 4 5"))
        assertTrue(script.contains("/tmp/.X11-unix/X\$_n"))
        assertTrue(script.contains("export DISPLAY=\"\$XDISPLAY\""))
        // Falls back to :0 with a warning when Xwayland is not up yet.
        assertTrue(script.contains("XDISPLAY=\":0\""))
        assertTrue(script.contains("WARNING: XWayland socket not found yet; DISPLAY=:0 (may be abstract)"))
    }

    @Test
    fun sourcesTawcCompatProfileAndHybrisProfile() {
        val script = buildWaylandSessionScript("startxfce4")
        assertTrue(script.contains(". /etc/profile.d/openvm-tawc-wayland.sh"))
        assertTrue(script.contains(". /etc/profile.d/zz-openvm-hybris.sh"))
    }

    @Test
    fun startCommandIsEmbeddedVerbatimInEchoAndLaunch() {
        val cmd = "gnome-session --disable-acceleration-check"
        val script = buildWaylandSessionScript(cmd)
        // echo banner quotes the command.
        assertTrue(script.contains("echo \"Starting desktop session: $cmd\""))
        // dbus-run-session branch receives the command unquoted (word splitting is intended).
        assertTrue(script.contains("dbus-run-session -- $cmd &"))
        // plain branch when dbus-run-session is unavailable (4-space indent after trimIndent).
        assertTrue(script.contains("\n    $cmd &"))
    }

    @Test
    fun sessionExitCodePropagatesThroughWait() {
        for (cmd in realStartCmds) {
            val script = buildWaylandSessionScript(cmd)
            // Session is started in the background, its pid captured …
            assertTrue("missing pid capture for $cmd", script.contains("SESSION_PID=\$!"))
            // … and the very last statement waits on it, so the wrapper's exit
            // status equals the session's exit status.
            assertTrue(
                "script must end with 'wait \$SESSION_PID' for $cmd",
                script.trimEnd().endsWith("wait \$SESSION_PID")
            )
        }
    }

    @Test
    fun keepsPanelWatchdogAndSwaybgFallback() {
        val script = buildWaylandSessionScript("startxfce4")
        assertTrue(script.contains("pgrep -x xfce4-panel"))
        assertTrue(script.contains("swaybg -c \"#000000\" 2>/dev/null &"))
        // Theme sync must not rewrite on empty xfconf reads (D-Bus blips).
        assertTrue(script.contains("LAST_KEY"))
        assertTrue(script.contains("[ -z \"\$THEME\" ] && [ -z \"\$ICON\" ]"))
    }

    @Test
    fun generatedScriptsAreValidShellForEveryRealStartCommand() {
        for (cmd in realStartCmds) {
            val script = buildWaylandSessionScript(cmd)
            val out = File.createTempFile("openvm-wayland-session", ".sh")
            try {
                out.writeText(script)
                val p = ProcessBuilder("sh", "-n", out.absolutePath).redirectErrorStream(true).start()
                val err = p.inputStream.bufferedReader().readText()
                assertEquals("syntax error for startCmd=$cmd:\n$err", 0, p.waitFor().toLong())
            } finally {
                out.delete()
            }
        }
    }
}
