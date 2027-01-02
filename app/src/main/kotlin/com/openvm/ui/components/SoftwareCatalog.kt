package com.openvm.ui.components

import com.openvm.Bootstrap

object SoftwareCatalog {
    fun defaultCatalogue(): List<Bootstrap.Choice> = listOf(
        Bootstrap.Choice("chromium", "Chromium Web Browser"),
        Bootstrap.Choice("firefox", "Firefox Web Browser"),
        Bootstrap.Choice("vlc", "VLC Media Player"),
        Bootstrap.Choice("mpv", "MPV Player"),
        Bootstrap.Choice("code-oss", "VS Code (OSS)"),
        Bootstrap.Choice("geany", "Geany IDE"),
        Bootstrap.Choice("thunar", "Thunar File Manager"),
        Bootstrap.Choice("pcmanfm", "PCManFM File Manager"),
        Bootstrap.Choice("dolphin", "Dolphin File Manager"),
        Bootstrap.Choice("ranger", "Ranger (Terminal FM)"),
        Bootstrap.Choice("nnn", "nnn (Fast Terminal FM)"),
        Bootstrap.Choice("neovim", "Neovim Editor"),
        Bootstrap.Choice("gimp", "GIMP Photo Editor"),
        Bootstrap.Choice("inkscape", "Inkscape Vector Graphics"),
        // Developer tools
        Bootstrap.Choice("nodejs", "Node.js"),
        Bootstrap.Choice("npm", "npm (Node packages)"),
        Bootstrap.Choice("python3", "Python 3"),
        Bootstrap.Choice("pip", "pip (Python packages)"),
        Bootstrap.Choice("git", "Git"),
        Bootstrap.Choice("buildtools", "Build tools (gcc, make)"),
        Bootstrap.Choice("opencode", "OpenCode AI CLI"),
        Bootstrap.Choice("gh", "GitHub CLI"),
        Bootstrap.Choice("htop", "htop"),
        Bootstrap.Choice("tmux", "tmux"),
        Bootstrap.Choice("jq", "jq"),
        Bootstrap.Choice("curl", "curl"),
        Bootstrap.Choice("wget", "wget"),
        // Server tools
        Bootstrap.Choice("sshd", "OpenSSH Server", "SSH in on port ${com.openvm.GuestServices.SSH_PORT} • autostarts as a service")
    )
}
