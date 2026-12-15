package com.openvm.restore

import com.openvm.PackageManagerRegistry
import java.io.File

/**
 * Pure distro detection helpers (no Android Context).
 * Used by [com.openvm.ContainerRestoreEngine] and unit tests.
 *
 * Command mapping is NOT done here — [com.openvm.PackageManagerRegistry] is the
 * single source of package-manager commands; this file only resolves *which*
 * distro id a rootfs/name refers to (canonical ids from the registry).
 */

/**
 * Parse `/etc/os-release` of an extracted rootfs into a lowercase key → value map.
 * Values are unquoted; empty values are dropped. Missing file → empty map.
 */
fun readOsRelease(rootfs: File): Map<String, String> {
    val f = File(rootfs, "etc/os-release")
    if (!f.isFile) return emptyMap()
    return try {
        f.readText().lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains('=') }
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                val key = line.substring(0, idx).trim().lowercase()
                var value = line.substring(idx + 1).trim()
                if (value.length >= 2 &&
                    ((value.startsWith("\"") && value.endsWith("\"")) ||
                        (value.startsWith("'") && value.endsWith("'")))
                ) {
                    value = value.substring(1, value.length - 1)
                }
                if (key.isEmpty() || value.isEmpty()) null else key to value
            }
            .toMap()
    } catch (_: Exception) {
        emptyMap()
    }
}

/** Guess app distro id from a backup filename / display string. */
fun detectDistroFromName(name: String): String? {
    val n = name.lowercase()
    return when {
        "artix" in n -> "artix"
        "parrot" in n -> "parrot"
        "manjaro" in n -> "manjaro"
        "tumbleweed" in n -> "opensuse-tumbleweed"
        "rocky" in n -> "rocky"
        "almalinux" in n -> "alma"
        "alma" in n -> "alma"
        "centos" in n -> "centos"
        "mageia" in n -> "mageia"
        "gentoo" in n -> "gentoo"
        "nixos-full" in n -> "nixos-full"
        "nixos" in n -> "nixos"
        "guix" in n -> "guix"
        "slackware" in n -> "slackware"
        "openwrt" in n -> "openwrt"
        "opensuse" in n -> "opensuse"
        "arch" in n -> "archlinux"
        "kali" in n -> "kali"
        "devuan" in n -> "devuan"
        "trisquel" in n -> "trisquel"
        "deepin" in n -> "deepin"
        "pardus" in n -> "pardus"
        "openkylin" in n -> "openkylin"
        "aosc" in n -> "aosc"
        "debian" in n -> "debian"
        "ubuntu" in n -> "ubuntu"
        "alpine" in n -> "alpine"
        "wolfi" in n -> "wolfi"
        "chimera" in n -> "chimera"
        "adelie" in n -> "adelie"
        "fedora" in n -> "fedora"
        "suse" in n -> "opensuse"
        "void" in n -> "void"
        else -> null
    }
}

/**
 * Detect distro from extracted rootfs `/etc/os-release` (ID + ID_LIKE first),
 * falling back to name heuristics, `etc/debian_version`, then [fallback].
 *
 * Canonical ids come from [PackageManagerRegistry.canonicalDistroId] so the ~40
 * supported distros resolve without Debian-style guesswork. Legacy outcomes are
 * preserved (e.g. `archlinux`, `opensuse-tumbleweed`, `alma`).
 */
fun detectDistroFromRootfs(rootfs: File, fallback: String = "alpine"): String {
    val osr = readOsRelease(rootfs)
    if (osr.isNotEmpty()) {
        // 1) Exact ID (e.g. ID=arch → "archlinux", ID=almalinux → "alma")
        osr["id"]?.let { id -> PackageManagerRegistry.canonicalDistroId(id)?.let { return it } }

        // 2) ID_LIKE tokens (e.g. ID_LIKE="rhel centos fedora", "arch", "debian")
        val idLike = osr["id_like"]
        if (!idLike.isNullOrBlank()) {
            for (token in idLike.split(Regex("[\\s'\"]+"))) {
                if (token.isNotBlank()) {
                    PackageManagerRegistry.canonicalDistroId(token)?.let { return it }
                }
            }
        }

        // 3) Name heuristics for odd os-release files (no usable ID/ID_LIKE).
        //    Order matters and mirrors the legacy detector.
        val hay = listOfNotNull(
            osr["name"], osr["pretty_name"], osr["id"], osr["id_like"]
        ).joinToString(" ").lowercase()
        when {
            "kali" in hay -> return "kali"
            "parrot" in hay -> return "parrot"
            "ubuntu" in hay -> return "ubuntu"
            "manjaro" in hay -> return "manjaro"
            "artix" in hay -> return "artix"
            "rocky" in hay -> return "rocky"
            "alma" in hay -> return "alma"
            "gentoo" in hay -> return "gentoo"
            "fedora" in hay -> return "fedora"
            "void" in hay -> return "void"
            "tumbleweed" in hay -> return "opensuse-tumbleweed"
            "opensuse" in hay || "suse" in hay -> return "opensuse"
            "debian" in hay -> return "debian"
            "alpine" in hay -> return "alpine"
            "arch" in hay -> return "archlinux"
        }
    }

    // 4) Debian family marker file (legacy behavior kept).
    if (File(rootfs, "etc/debian_version").isFile) return "debian"

    return fallback
}
