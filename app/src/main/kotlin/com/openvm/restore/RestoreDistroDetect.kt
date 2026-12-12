package com.openvm.restore

import java.io.File

/**
 * Pure distro detection helpers (no Android Context).
 * Used by [com.openvm.ContainerRestoreEngine] and unit tests.
 */

/** Guess app distro id from a backup filename / display string. */
fun detectDistroFromName(name: String): String? {
    val n = name.lowercase()
    return when {
        n.contains("artix") -> "artix"
        n.contains("parrot") -> "parrot"
        n.contains("manjaro") -> "manjaro"
        n.contains("rocky") -> "rocky"
        n.contains("alma") -> "alma"
        n.contains("gentoo") -> "gentoo"
        n.contains("tumbleweed") -> "opensuse-tumbleweed"
        n.contains("arch") -> "archlinux"
        n.contains("kali") -> "kali"
        n.contains("debian") -> "debian"
        n.contains("ubuntu") -> "ubuntu"
        n.contains("alpine") -> "alpine"
        n.contains("fedora") -> "fedora"
        n.contains("void") -> "void"
        n.contains("suse") -> "opensuse"
        else -> null
    }
}

/** Detect distro from extracted rootfs /etc/os-release. */
fun detectDistroFromRootfs(rootfs: File, fallback: String = "alpine"): String {
    val osRelease = File(rootfs, "etc/os-release")
    if (!osRelease.isFile) return fallback
    return try {
        val content = osRelease.readText().lowercase()
        when {
            // ID_LIKE=debian distros must be checked before the "debian" catch
            content.contains("kali") -> "kali"
            content.contains("parrot") -> "parrot"
            content.contains("ubuntu") -> "ubuntu"
            // ID_LIKE=arch distros before the generic "arch" catch
            content.contains("manjaro") -> "manjaro"
            content.contains("artix") -> "artix"
            content.contains("rocky") -> "rocky"
            content.contains("alma") -> "alma"
            content.contains("gentoo") -> "gentoo"
            content.contains("fedora") -> "fedora"
            content.contains("void") -> "void"
            // tumbleweed before the generic "suse" catch
            content.contains("tumbleweed") -> "opensuse-tumbleweed"
            content.contains("opensuse") || content.contains("suse") -> "opensuse"
            content.contains("debian") -> "debian"
            content.contains("alpine") -> "alpine"
            content.contains("arch") -> "archlinux"
            else -> fallback
        }
    } catch (_: Exception) {
        fallback
    }
}
