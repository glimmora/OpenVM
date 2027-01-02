package com.openvm

import org.json.JSONArray
import org.json.JSONObject

/**
 * Represents a single Linux container installation.
 * Each container has its own rootfs directory, distro, desktop environment,
 * and installed software. Multiple containers can coexist simultaneously.
 */
data class ContainerConfig(
    val id: String,
    val distro: String, // alpine/debian/ubuntu/kali/archlinux/fedora/void/opensuse/artix
    val de: String, // "xfce4", "mate", "lxqt", "none"
    val wm: String, // "openbox", "i3", "awesome", "none"
    val name: String, // User-facing display name, e.g. "Alpine + MATE"
    val username: String, // Non-root username
    val software: List<String>, // Installed software IDs
    val createdAt: Long, // Epoch millis
    val isInstalled: Boolean, // true when setup is complete
    val installRecommends: Boolean = false, // true to install recommended packages
    // "x11" or "wayland"
    val guiMode: String = "x11",
    // Session identity mode picked at creation time:
    //  USER_TYPE_SUDO - default; session runs root-backed with a cosmetic username
    //                   and a working `sudo` shim (best package-manager compatibility)
    //  USER_TYPE_ROOT - clean root identity, no username alias
    //  USER_TYPE_USER - restricted unprivileged session (proot -i uid:gid); no direct
    //                   package installs; `sudo` re-execs the command as fake-root
    val userType: String = USER_TYPE_SUDO,
    // --- Provisioning / install-recovery fields (pipeline + account management) ---
    // Set by SetupForegroundService when an install attempt fails; the UI turns this
    // into an "Install failed — Retry" card state instead of a stuck 0% container.
    val installFailed: Boolean = false,
    // Name of the provisioned guest account (wizard default "openvm"); null until
    // provisioning runs.
    val defaultUser: String? = null,
    // Guest hostname applied at provisioning time (from the wizard) when set.
    val hostname: String? = null,
    // Login shell chosen in the wizard for the provisioned guest account.
    val defaultShell: String? = null,
    // Mirrors the rootfs provisioning marker so restored backups keep their flags.
    val accountProvisioned: Boolean = false,
    // True when the root credential was synced with the user password (sudo/su path).
    val rootPasswordSet: Boolean = false
) {
    /**
     * Alias used by the provisioning/identity helpers: maps the canonical
     * [userType] onto the friendlier vocabulary of the account-management layer.
     */
    val identityMode: String
        get() = when (userType) {
            USER_TYPE_ROOT -> "root"
            USER_TYPE_USER -> "restricted"
            else -> "sudoer"
        }

    /** Session runs as the restricted non-root user (proot -i uid:gid). */
    fun isUserMode(): Boolean = userType == USER_TYPE_USER

    /** Session presents as classic root (no uid0 passwd alias, no sudo shim). */
    fun isRootMode(): Boolean = userType == USER_TYPE_ROOT

    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("distro", distro)
            put("de", de)
            put("wm", wm)
            put("name", name)
            put("username", username)
            put("software", JSONArray(software))
            put("createdAt", createdAt)
            put("isInstalled", isInstalled)
            put("installRecommends", installRecommends)
            put("guiMode", guiMode)
            put("userType", userType)
            put("installFailed", installFailed)
            put("defaultUser", defaultUser ?: "")
            put("hostname", hostname ?: "")
            put("defaultShell", defaultShell ?: "")
            put("accountProvisioned", accountProvisioned)
            put("rootPasswordSet", rootPasswordSet)
        }
    }

    companion object {
        const val USER_TYPE_SUDO = "sudo"
        const val USER_TYPE_ROOT = "root"
        const val USER_TYPE_USER = "user"

        // Friendlier identity-mode vocabulary used by the provisioning/account layer.
        const val IDENTITY_MODE_SUDOER = "sudoer"
        const val IDENTITY_MODE_ROOT = "root"
        const val IDENTITY_MODE_RESTRICTED = "restricted"

        /** Maps the account-layer identity vocabulary onto the canonical [userType]. */
        fun userTypeForIdentityMode(mode: String): String = when (mode) {
            IDENTITY_MODE_ROOT -> USER_TYPE_ROOT
            IDENTITY_MODE_RESTRICTED -> USER_TYPE_USER
            else -> USER_TYPE_SUDO
        }

        fun isKnownUserType(value: String?): Boolean =
            value == USER_TYPE_SUDO || value == USER_TYPE_ROOT || value == USER_TYPE_USER

        fun fromJson(json: JSONObject): ContainerConfig {
            val softwareArray = json.optJSONArray("software") ?: JSONArray()
            val softwareList = mutableListOf<String>()
            for (i in 0 until softwareArray.length()) {
                softwareList.add(softwareArray.getString(i))
            }
            return ContainerConfig(
                id = json.getString("id"),
                distro = json.optString("distro", "alpine"),
                de = json.optString("de", "xfce4"),
                wm = json.optString("wm", "none"),
                name = json.optString("name", "Linux Container"),
                username = json.optString("username", "OpenVM"),
                software = softwareList,
                createdAt = json.optLong("createdAt", System.currentTimeMillis()),
                isInstalled = json.optBoolean("isInstalled", false),
                installRecommends = json.optBoolean("installRecommends", false),
                guiMode = json.optString("guiMode", "x11"),
                userType = json.optString("userType", USER_TYPE_SUDO),
                installFailed = json.optBoolean("installFailed", false),
                defaultUser = json.optString("defaultUser", "").ifBlank { null },
                hostname = json.optString("hostname", "").ifBlank { null },
                defaultShell = json.optString("defaultShell", "").ifBlank { null },
                accountProvisioned = json.optBoolean("accountProvisioned", false),
                rootPasswordSet = json.optBoolean("rootPasswordSet", false)
            )
        }

        /** Human-readable label for a desktop environment ID */
        fun deLabel(de: String): String = when (de) {
            "xfce4", "xfce" -> "XFCE"
            "mate" -> "MATE"
            "lxqt" -> "LXQt"
            "kde" -> "KDE"
            "cinnamon" -> "Cinnamon"
            "lxde" -> "LXDE"
            "icewm" -> "IceWM"
            "i3" -> "i3"
            "ubuntu-de" -> "Ubuntu Desktop"
            "ubuntu-wm" -> "Ubuntu WM"
            "openbox" -> "Openbox"
            "hyprland" -> "Hyprland"
            "none" -> "No Desktop"
            else -> de.uppercase()
        }

        /** Human-readable label for a distro ID */
        fun distroLabel(distro: String): String = when (distro) {
            "alpine" -> "Alpine"
            "debian" -> "Debian"
            "ubuntu" -> "Ubuntu"
            "kali" -> "Kali Linux"
            "archlinux" -> "Arch Linux"
            "fedora" -> "Fedora"
            "void" -> "Void Linux"
            "opensuse" -> "openSUSE Leap"
            "opensuse-tumbleweed" -> "openSUSE Tumbleweed"
            "artix" -> "Artix"
            "manjaro" -> "Manjaro"
            "omarchy" -> "Omarchy"
            "linuxmint" -> "Linux Mint"
            "tails" -> "Tails"
            "blankon" -> "BlankOn"
            "rocky" -> "Rocky Linux"
            "alma" -> "AlmaLinux"
            "parrot" -> "Parrot Security"
            "gentoo" -> "Gentoo"
            else -> distro.replaceFirstChar { it.uppercase() }
        }

        /** Accent color for each distro */
        fun distroColor(distro: String): Int = when (distro) {
            "alpine" -> 0xFF00E5FF.toInt() // Cyan
            "debian" -> 0xFFD63384.toInt() // Magenta/Red
            "ubuntu" -> 0xFFE95420.toInt() // Ubuntu Orange
            "kali" -> 0xFF2777FF.toInt() // Kali Blue
            "archlinux" -> 0xFF1793D1.toInt() // Arch Blue
            "fedora" -> 0xFF3C6EB4.toInt()
            "void" -> 0xFF478061.toInt()
            "opensuse" -> 0xFF73BA25.toInt()
            "opensuse-tumbleweed" -> 0xFF73BA25.toInt()
            "artix" -> 0xFF10A0CC.toInt()
            "manjaro" -> 0xFF35BF5C.toInt()
            "omarchy" -> 0xFF3FB950.toInt()
            "linuxmint" -> 0xFF87CF3E.toInt()
            "tails" -> 0xFF4A90D9.toInt()
            "blankon" -> 0xFFE23E2B.toInt()
            "rocky" -> 0xFF10B981.toInt()
            "alma" -> 0xFF0B5394.toInt()
            "parrot" -> 0xFF0FB7DB.toInt()
            "gentoo" -> 0xFF54487A.toInt()
            else -> 0xFF00E5FF.toInt()
        }
    }
}
