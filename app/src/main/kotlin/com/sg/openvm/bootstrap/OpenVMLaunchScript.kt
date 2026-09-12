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
    return openVMLaunchScriptPart1(
        username, homeDir, selectedGuiMode, selectedDE, startCmd, gpuEnv
    ) + "\n" + openVMLaunchScriptPart2(
        username, homeDir, selectedGuiMode, selectedDE, startCmd, gpuEnv
    ) + "\n" + openVMLaunchScriptPart3(
        username, homeDir, selectedGuiMode, selectedDE, startCmd, gpuEnv
    ) + "\n" + openVMLaunchScriptPart4(
        username, homeDir, selectedGuiMode, selectedDE, startCmd, gpuEnv
    )
}
