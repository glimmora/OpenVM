package com.openvm.bootstrap

/**
 * Pure helpers extracted from [com.openvm.Bootstrap] for testability
 * and to keep Bootstrap under the 1000-line project limit.
 */

/** Map a 0–1 fraction into an overall progress band [start, end]. */
fun overallProgress(start: Int, end: Int, fraction: Float): Int {
    val f = fraction.coerceIn(0f, 1f)
    return (start + (end - start) * f).toInt().coerceIn(0, 100)
}

/**
 * Characters that may survive into values interpolated verbatim into generated
 * guest shell scripts (openvm-launch / openvm-wayland-session).
 *
 * Usernames, DE ids, GUI modes and start commands arrive from the wizard, from
 * a restored backup's embedded config JSON, or from image-baked `/home`
 * directory names — none of which the script generator can trust. Quotes, `$`,
 * backticks, semicolons, `|`, spaces… can all break out of the generated
 * quoting and inject commands into the fake-root session script, so everything
 * outside `[A-Za-z0-9._-]` (+ [extra], e.g. `/` for paths or a space for
 * multi-word start commands) is dropped.
 *
 * Returns [fallback] when nothing safe remains.
 */
internal fun sanitizeScriptToken(value: String, extra: String = "", fallback: String): String {
    val allowed = extra.toSet() +
        ('a'..'z').toSet() + ('A'..'Z').toSet() + ('0'..'9').toSet() +
        setOf('.', '_', '-')
    val cleaned = value.filter { it in allowed }
    return cleaned.ifEmpty { fallback }
}

/** Software (llvmpipe) GPU env exports embedded into openvm-launch. */
const val SOFTWARE_GPU_ENV: String =
    "export LIBGL_ALWAYS_SOFTWARE=1\n" +
    "export GALLIUM_DRIVER=llvmpipe\n" +
    "export MESA_LOADER_DRIVER_OVERRIDE=swrast\n" +
    "export MESA_DEBUG=silent\n" +
    "export MOZ_GL_ALWAYS_SOFTWARE=1\n" +
    "export MOZ_WEBGL_FORCE_OPENGL=1\n"

/**
 * Resolve the primary desktop/session start command for openvm-launch.
 * Arch + XFCE + X11 uses the mini session (avoids Firefox session restore OOM).
 */
fun resolveStartCmd(
    isArchRootfs: Boolean,
    selectedGuiMode: String,
    selectedDE: String,
    selectedWM: String
): String {
    if (selectedDE == "hyprland") {
        return "Hyprland"
    }
    val archXfceMini = isArchRootfs && selectedGuiMode != "wayland" &&
        (selectedDE == "xfce4" || selectedDE == "none" || selectedDE.isBlank())
    return when {
        archXfceMini -> "/usr/local/bin/openvm-xfce-session"
        selectedDE != "none" -> when (selectedDE) {
            "xfce4" -> if (selectedGuiMode == "wayland") "startxfce4 --wayland" else "startxfce4"
            "lxqt" -> "lxqt-session"
            "mate" -> "mate-session"
            "kde" -> if (selectedGuiMode == "wayland") "startplasma-wayland" else "startplasma-x11"
            "cinnamon" -> "cinnamon-session-cinnamon"
            "lxde" -> "startlxde"
            "icewm" -> "icewm-session"
            "i3" -> "i3"
            "openbox" -> "openbox-session"
            "ubuntu-de" -> "gnome-session --disable-acceleration-check"
            else -> "startxfce4"
        }
        selectedWM != "none" -> when (selectedWM) {
            "openbox" -> "openbox-session"
            "awesome" -> "awesome"
            "i3" -> "i3"
            "ubuntu-wm" -> "mutter"
            // Unknown WM ids pass through into generated shell — strip every
            // shell-active character (restored backups can carry hostile values).
            // WM ids are single tokens: no spaces, paths keep their slash.
            else -> sanitizeScriptToken(selectedWM, extra = "/", fallback = "openbox")
        }
        else -> if (isArchRootfs && selectedGuiMode != "wayland") {
            "/usr/local/bin/openvm-xfce-session"
        } else {
            "startxfce4"
        }
    }
}

/** Fallback session command when the primary start command is unavailable. */
fun resolveStartCmdFallback(
    isArchRootfs: Boolean,
    selectedGuiMode: String,
    selectedDE: String,
    selectedWM: String
): String {
    if (selectedDE == "hyprland") {
        return "Hyprland"
    }
    val archXfceMini = isArchRootfs && selectedGuiMode != "wayland" &&
        (selectedDE == "xfce4" || selectedDE == "none" || selectedDE.isBlank())
    return when {
        archXfceMini || (isArchRootfs && selectedGuiMode != "wayland") ->
            "/usr/local/bin/openvm-xfce-session"
        selectedDE != "none" -> when (selectedDE) {
            "xfce4" -> "startxfce4"
            "lxqt" -> "lxqt-session"
            "mate" -> "mate-session"
            "kde" -> "startplasma-x11"
            "cinnamon" -> "cinnamon-session-cinnamon"
            "lxde" -> "startlxde"
            "icewm" -> "icewm-session"
            "i3" -> "i3"
            "openbox" -> "openbox-session"
            "ubuntu-de" -> "gnome-session --disable-acceleration-check"
            else -> "startxfce4"
        }
        selectedWM != "none" -> when (selectedWM) {
            "openbox" -> "openbox-session"
            "awesome" -> "awesome"
            "i3" -> "i3"
            "ubuntu-wm" -> "mutter"
            // Unknown WM ids pass through into generated shell — strip every
            // shell-active character (restored backups can carry hostile values).
            // WM ids are single tokens: no spaces, paths keep their slash.
            else -> sanitizeScriptToken(selectedWM, extra = "/", fallback = "openbox")
        }
        else -> "startxfce4"
    }
}

fun guestHomeDir(username: String): String =
    if (username == "root") "/root" else "/home/$username"
