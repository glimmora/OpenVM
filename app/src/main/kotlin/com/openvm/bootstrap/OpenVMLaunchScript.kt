package com.openvm.bootstrap

/**
 * Builds `/usr/local/bin/openvm-launch` for a guest rootfs.
 * Script body is split across part files to stay under the 1000-line limit.
 */
fun buildOpenVMLaunchScript(
    username: String,
    homeDir: String,
    selectedGuiMode: String,
    selectedDE: String,
    startCmd: String,
    gpuEnv: String
): String {
    // Every parameter below is interpolated verbatim into the generated shell
    // script, including inside double quotes and unquoted command words. The
    // values come from the wizard, a restored backup's config JSON, or
    // image-baked /home directory names — so strip every shell-active
    // character up front: a username like `O"VM'; cmd` would otherwise break
    // out of the quoting and inject commands into the fake-root session script.
    val safeUsername = sanitizeScriptToken(username, fallback = "OpenVM")
    val safeHomeDir = sanitizeScriptToken(homeDir, extra = "/", fallback = "/home/OpenVM")
        // No ".." components can survive either (path traversal in a poisoned
        // homeDir from a backup manifest).
        .replace("..", "")
        .ifEmpty { "/home/OpenVM" }
    val safeGuiMode = sanitizeScriptToken(selectedGuiMode, fallback = "x11")
    val safeDE = sanitizeScriptToken(selectedDE, fallback = "xfce4")
    // startCmd legitimately contains spaces ("startxfce4 --wayland") and paths.
    val safeStartCmd = sanitizeScriptToken(startCmd, extra = "/ ", fallback = "startxfce4")
    return openVMLaunchScriptPart1(
        safeUsername, safeHomeDir, safeGuiMode, safeDE, safeStartCmd, gpuEnv
    ) + "\n" + openVMLaunchScriptPart2(
        safeUsername, safeHomeDir, safeGuiMode, safeDE, safeStartCmd, gpuEnv
    ) + "\n" + openVMLaunchScriptPart3(
        safeUsername, safeHomeDir, safeGuiMode, safeDE, safeStartCmd, gpuEnv
    ) + "\n" + openVMLaunchScriptPart4(
        safeUsername, safeHomeDir, safeGuiMode, safeDE, safeStartCmd, gpuEnv
    )
}
