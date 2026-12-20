package com.openvm

import com.openvm.restore.readOsRelease
import java.io.File

/**
 * Single source of truth for "which package manager does distro X use" (I-08).
 * No distro may fall back to Debian/apt implicitly — the registry decides.
 *
 * [PmInfo.updateCmd]/[installCmd]/[removeCmd]/[tinyPkg] are nullable on purpose:
 *  - source-based distros (`minimal = true`) have no safe automatic update flow
 *    (gentoo/guix/nix/slackware/openwrt) → `updateCmd = null`;
 *  - tarball-only distros (slackware) have no pm at all → all commands null;
 *  - `tinyPkg == null` → UI must not offer a "tiny package" install action.
 *
 * Consumers: [DistroPackageTips], [SnippetStore], [GuiRootfsPrep],
 * [com.openvm.restore.detectDistroFromRootfs] (canonical id resolution).
 */
data class PmInfo(
    val id: String,
    val updateCmd: String?,
    val installCmd: String?,
    val removeCmd: String?,
    val tinyPkg: String?,
    /** Source-based / minimal distro: tips only, no automatic update flow. */
    val minimal: Boolean = false
)

object PackageManagerRegistry {

    // ── Package manager table ─────────────────────────────────────────────────

    val APT = PmInfo("apt", "apt update && apt upgrade -y", "apt install -y", "apt remove -y", "file")
    val DNF = PmInfo("dnf", "dnf upgrade -y", "dnf install -y", "dnf remove -y", "tree")
    val YUM = PmInfo("yum", "yum update -y", "yum install -y", "yum remove -y", "tree")
    val PACMAN = PmInfo("pacman", "pacman -Syu --noconfirm", "pacman -S --needed --noconfirm", "pacman -Rns --noconfirm", "tree")
    val APK = PmInfo("apk", "apk update && apk upgrade", "apk add", "apk del", "file")
    val ZYPPER = PmInfo("zypper", "zypper refresh && zypper update", "zypper --non-interactive install", "zypper --non-interactive remove", "tree")
    val XBPS = PmInfo("xbps", "xbps-install -Su -y", "xbps-install -y", "xbps-remove -y", "tree")
    val OPKG = PmInfo("opkg", null, "opkg install", "opkg remove", null, minimal = true)
    val NIX = PmInfo("nix", null, "nix-env -iA", "nix-env -e", null, minimal = true)
    val GUIX = PmInfo("guix", null, "guix install", "guix remove", null, minimal = true)
    val EMERGE = PmInfo("emerge", null, "emerge", "emerge -C", null, minimal = true)
    val NONE = PmInfo("none", null, null, null, null, minimal = true)

    // ── Canonical distro id → package manager (40 ids) ────────────────────────

    private val canonicalPm: Map<String, PmInfo> = mapOf(
        // apt family (10)
        "debian" to APT, "ubuntu" to APT, "kali" to APT, "parrot" to APT,
        "devuan" to APT, "trisquel" to APT, "deepin" to APT, "pardus" to APT,
        "openkylin" to APT, "aosc" to APT,
        // dnf family (14)
        "fedora" to DNF, "rocky" to DNF, "alma" to DNF, "centos" to DNF,
        "oracle" to DNF, "ubi" to DNF, "amazonlinux" to DNF, "openeuler" to DNF,
        "photon" to DNF, "anolis" to DNF, "tencentos" to DNF, "azurelinux" to DNF,
        "mageia" to DNF, "alt" to DNF,
        // pacman family (3, arch + archlinux counted as the 40 ids)
        "archlinux" to PACMAN, "manjaro" to PACMAN, "artix" to PACMAN,
        // apk family (4)
        "alpine" to APK, "wolfi" to APK, "chimera" to APK, "adelie" to APK,
        // zypper family (2)
        "opensuse" to ZYPPER, "opensuse-tumbleweed" to ZYPPER,
        // xbps (1)
        "void" to XBPS,
        // nix / guix (3)
        "nixos" to NIX, "nixos-full" to NIX, "guix" to GUIX,
        // source-based / minimal (3)
        "gentoo" to EMERGE, "slackware" to NONE, "openwrt" to OPKG
    )

    /** Spelling / legacy variants → canonical distro id. */
    private val aliases: Map<String, String> = mapOf(
        // arch spellings (ID=arch on Arch proper, archarm on Arch ARM)
        "arch" to "archlinux", "archarm" to "archlinux", "archarm64" to "archlinux",
        "arch-linux" to "archlinux", "archlinuxarm" to "archlinux",
        "manjaro-arm" to "manjaro",
        // debian family variants
        "raspbian" to "debian", "linuxmint" to "ubuntu", "mint" to "ubuntu",
        // rpm family variants
        "almalinux" to "alma", "centos-stream" to "centos", "centoslinux" to "centos",
        "oraclelinux" to "oracle", "amzn" to "amazonlinux", "amazon" to "amazonlinux",
        "mariner" to "azurelinux", "cbl-mariner" to "azurelinux",
        "altlinux" to "alt",
        // suse family variants
        "opensuse-leap" to "opensuse", "opensuse-microos" to "opensuse",
        "opensuse-tumbleweed" to "opensuse-tumbleweed", "suse" to "opensuse",
        // other variants
        "void-linux" to "void",
        "guix-system" to "guix",
        "chimeralinux" to "chimera",
        "postmarketos" to "alpine"
    )

    /** Normalize a raw distro id (os-release ID / ID_LIKE token / UI id) → canonical id. */
    fun canonicalDistroId(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val k = raw.trim().lowercase().replace('_', '-')
        if (k.isEmpty()) return null
        return if (k in canonicalPm) k else aliases[k]
    }

    /** Distro id (raw/aliased) → its package manager, or null when unknown. */
    fun forDistro(distroId: String?): PmInfo? =
        canonicalDistroId(distroId)?.let { canonicalPm[it] }

    /**
     * Detect the package manager of an extracted rootfs from `/etc/os-release`
     * (ID first, then ID_LIKE tokens, then name heuristics). RPM distros that
     * ship yum instead of dnf (CentOS 7) fall back to [YUM] via a binary check.
     * Never fabricates a package manager: unknown rootfs → null.
     */
    fun forRootfs(rootfs: File): PmInfo? {
        val osr = readOsRelease(rootfs)
        if (osr.isNotEmpty()) {
            osr["id"]?.let { id -> forDistro(id)?.let { return it } }
            osr["id_like"].orEmpty()
                .split(Regex("[\\s'\"]+"))
                .forEach { token -> if (token.isNotBlank()) forDistro(token)?.let { return it } }
            // Name heuristics for odd os-release files without usable ID/ID_LIKE.
            // Order mirrors legacy com.openvm.restore.detectDistroFromRootfs.
            val hay = listOfNotNull(
                osr["name"], osr["pretty_name"], osr["id"], osr["id_like"]
            ).joinToString(" ").lowercase()
            for (needle in listOf(
                "kali", "parrot", "ubuntu", "manjaro", "artix", "rocky",
                "alma", "almalinux", "gentoo", "fedora", "void",
                "tumbleweed", "suse", "debian", "alpine", "arch",
                "centos", "mageia", "nixos", "guix", "slackware", "openwrt",
                "wolfi", "chimera", "adelie"
            )) {
                if (needle in hay) {
                    val probe = when (needle) {
                        "suse" -> "opensuse"
                        "almalinux" -> "alma"
                        else -> needle
                    }
                    forDistro(probe)?.let { return it }
                }
            }
        }
        // Debian family marker file (kept from legacy detection).
        if (File(rootfs, "etc/debian_version").isFile) return APT
        return null
    }

    /** Resolve pm for a rootfs with the dnf→yum fallback applied. */
    fun forRootfsWithFallback(rootfs: File): PmInfo? {
        val pm = forRootfs(rootfs) ?: return null
        if (pm === DNF &&
            !File(rootfs, "usr/bin/dnf").isFile &&
            File(rootfs, "usr/bin/yum").isFile
        ) {
            return YUM
        }
        return pm
    }

    /** Firefox package name per pm id, or null when the distro has no Firefox package. */
    fun firefoxPkg(pmId: String): String? = when (pmId) {
        "apt", "pacman", "dnf", "yum", "apk", "xbps" -> "firefox"
        "zypper" -> "MozillaFirefox" // openSUSE
        "emerge" -> "www-client/firefox" // Gentoo
        "nix" -> "nixos.firefox" // nix-env -iA nixos.firefox
        "guix" -> "firefox"
        else -> null // opkg/none: no Firefox package
    }
}
