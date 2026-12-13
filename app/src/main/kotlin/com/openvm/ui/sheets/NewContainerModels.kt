package com.openvm.ui.sheets

import android.app.ActivityManager
import android.content.Context
import androidx.compose.ui.graphics.Color
import com.openvm.R
import com.openvm.ContainerConfig
import com.openvm.ContainerImageCatalog
import com.openvm.ui.theme.*

internal data class DistroOption(
    val id: String,
    val name: String,
    val desc: String,
    val iconRes: Int,
    val color: Color
)

internal data class DEOption(
    val id: String,
    val name: String,
    val desc: String,
    val iconRes: Int,
    val color: Color
)

/**
 * Canonical distro order for the new-environment picker:
 * Alpine | Debian first, then other published distros.
 * The v2 catalog expansion (2026-12) added manjaro, openSUSE Tumbleweed,
 * Rocky, Alma, Parrot and Gentoo.
 * The v6 picker expansion (2026-12) completes the catalog grid: every distro
 * with a published golden image in manifest.json now has a picker card —
 * opensuse/void/artix were promoted from the coming-soon preview row, and 21
 * new cards (v3–v5 image waves) were added below with per-brand vector icons.
 */
internal val distros = listOf(
    DistroOption("alpine", "Alpine", "Lightweight", R.drawable.ic_alpine, DistroAlpine),
    DistroOption("debian", "Debian", "Stable • Large", R.drawable.ic_debian, DistroDebian),
    DistroOption("ubuntu", "Ubuntu", "User-friendly", R.drawable.ic_ubuntu, DistroUbuntu),
    DistroOption("fedora", "Fedora", "dnf • Workstation", R.drawable.ic_fedora, DistroFedora),
    DistroOption("archlinux", "Arch Linux", "Rolling • experimental", R.drawable.ic_archlinux, DistroArch),
    DistroOption("kali", "Kali Linux", "Rolling • Security", R.drawable.ic_kali, DistroKali),
    DistroOption("manjaro", "Manjaro", "Arch • Friendly", R.drawable.ic_manjaro, DistroManjaro),
    DistroOption("opensuse-tumbleweed", "openSUSE TW", "Rolling • Fresh", R.drawable.ic_opensuse, DistroTumbleweed),
    DistroOption("rocky", "Rocky Linux", "RHEL • Stable", R.drawable.ic_rocky, DistroRocky),
    DistroOption("alma", "AlmaLinux", "RHEL • Stable", R.drawable.ic_alma, DistroAlma),
    DistroOption("parrot", "Parrot Security", "Debian • Pentest", R.drawable.ic_parrot, DistroParrot),
    DistroOption("gentoo", "Gentoo", "Source-based", R.drawable.ic_gentoo, DistroGentoo),
    // promoted from the coming-soon preview row (images published in v1.0.0)
    DistroOption("opensuse", "openSUSE", "zypper • Leap", R.drawable.ic_opensuse, DistroOpenSuse),
    DistroOption("void", "Void Linux", "xbps • Light", R.drawable.ic_void, DistroVoid),
    DistroOption("artix", "Artix", "Arch • no systemd", R.drawable.ic_artix, DistroArtix),
    // v3–v5 image waves: new cards (2026-12)
    DistroOption("centos", "CentOS Stream", "RHEL • Upstream", R.drawable.ic_centos, DistroCentos),
    DistroOption("oracle", "Oracle Linux", "RHEL • Free", R.drawable.ic_oracle, DistroOracle),
    DistroOption("ubi", "Red Hat UBI", "RHEL • Universal", R.drawable.ic_ubi, DistroUbi),
    DistroOption("devuan", "Devuan", "Debian • No systemd", R.drawable.ic_devuan, DistroDevuan),
    DistroOption("mageia", "Mageia", "RPM • Community", R.drawable.ic_mageia, DistroMageia),
    DistroOption("alt", "ALT Linux", "RPM • Independent", R.drawable.ic_alt, DistroAlt),
    DistroOption("pardus", "Pardus", "TR • Debian", R.drawable.ic_pardus, DistroPardus),
    DistroOption("trisquel", "Trisquel", "FSF • Ubuntu", R.drawable.ic_trisquel, DistroTrisquel),
    DistroOption("deepin", "deepin", "DDE • Elegant", R.drawable.ic_deepin, DistroDeepin),
    DistroOption("openkylin", "openKylin", "UKUI • Desktop", R.drawable.ic_openkylin, DistroOpenKylin),
    DistroOption("openeuler", "openEuler", "RPM • Huawei", R.drawable.ic_openeuler, DistroOpenEuler),
    DistroOption("anolis", "Anolis OS", "RHEL • CN", R.drawable.ic_anolis, DistroAnolis),
    DistroOption("tencentos", "TencentOS", "Tencent • Server", R.drawable.ic_tencentos, DistroTencentos),
    DistroOption("aosc", "AOSC OS", "oma • Rolling", R.drawable.ic_aosc, DistroAosc),
    DistroOption("amazonlinux", "Amazon Linux", "AWS • AL2023", R.drawable.ic_amazonlinux, DistroAmazonLinux),
    DistroOption("azurelinux", "Azure Linux", "Microsoft • dnf5", R.drawable.ic_azurelinux, DistroAzureLinux),
    DistroOption("photon", "Photon OS", "VMware • tdnf", R.drawable.ic_photon, DistroPhoton),
    DistroOption("nixos", "NixOS", "Declarative • Nix", R.drawable.ic_nixos, DistroNixos),
    DistroOption("chimera", "Chimera", "BSD • Light", R.drawable.ic_chimera, DistroChimera),
    DistroOption("adelie", "Adélie", "Light • POSIX", R.drawable.ic_adelie, DistroAdelie),
    DistroOption("wolfi", "Wolfi", "Apk • Tiny", R.drawable.ic_wolfi, DistroWolfi),
    // v6 wave additions (2026-12, terminal-only research-verified distros)
    DistroOption("guix", "GNU Guix", "Functional • Store", R.drawable.ic_guix, DistroGuix),
    DistroOption("slackware", "Slackware", "Classic • Rolling", R.drawable.ic_slackware, DistroSlackware),
    DistroOption("openwrt", "OpenWrt", "Router • Tiny", R.drawable.ic_openwrt, DistroOpenwrt),
    DistroOption("nixos-full", "NixOS Full", "Zokor • Real OS", R.drawable.ic_nixos_full, DistroNixosFull),
)

/**
 * Distros that are installable only via live package bootstrap (legacy method).
 * Catalog / prebuilt still treats unpublished ids as coming-soon until golden images exist.
 */
internal val legacyPackageInstallDistros: List<DistroOption>
    get() = knownPickerDistros

internal fun distroVisibleOnInstallPicker(distroId: String): Boolean = distroId != "omarchy"

/** Published picker cards plus preview (coming-soon) cards. */
internal fun pickerDistros(): List<DistroOption> =
    (distros + comingSoonDistros).filter { distroVisibleOnInstallPicker(it.id) }

/** Published picker cards plus preview (coming-soon) cards. */
internal val knownPickerDistros: List<DistroOption>
    get() = pickerDistros()

/**
 * Coming-soon row for the catalog/prebuilt picker (not selectable there)
 * until a golden image for that id appears in the GitHub catalog.
 * Legacy package install uses [legacyPackageInstallDistros] so these become selectable.
 *
 * Empty since the v6 picker expansion: every distro with a published golden
 * image (36 ids) now has a regular card in [distros], so there is nothing
 * left to preview. Future distros can be listed here again pre-release.
 */
internal val comingSoonDistros: List<DistroOption> = emptyList()

/**
 * Catalog / prebuilt picker: cards for distros that have a published image.
 * Includes ids that still live in [comingSoonDistros] once GitHub ships them,
 * so a catalog push does not stay stuck behind a hardcoded SOON badge.
 */
internal fun catalogInstallableDistros(
    publishedIds: Collection<String>,
): List<DistroOption> {
    val ids = publishedIds.toSet()
    return orderDistrosForPicker(pickerDistros().filter { it.id in ids })
}

/**
 * Preview cards that should show SOON in catalog mode — unpublished only.
 * A distro listed in [publishedIds] is never shown as coming soon.
 */
internal fun comingSoonCardsForCatalog(
    publishedIds: Collection<String>,
): List<DistroOption> {
    val ids = publishedIds.toSet()
    return comingSoonDistros.filter { distroVisibleOnInstallPicker(it.id) && it.id !in ids }
}

/** Distro ids pinned to the first row of the picker (Alpine | Debian). */
internal val firstRowDistroOrder = listOf("alpine", "debian")

/**
 * Alpine + Debian first (side by side in a 2-column grid), other distros after.
 * Missing Alpine/Debian ids are skipped; others keep relative [distros] order.
 */
internal fun orderDistrosForPicker(options: List<DistroOption>): List<DistroOption> {
    val (firstRow, rest) = splitDistrosForPicker(options)
    return firstRow + rest
}

/**
 * First-row (Alpine/Debian) vs remaining lists for the sectioned picker UI.
 */
internal fun splitDistrosForPicker(
    options: List<DistroOption>,
): Pair<List<DistroOption>, List<DistroOption>> {
    if (options.isEmpty()) return emptyList<DistroOption>() to emptyList()
    val byId = options.associateBy { it.id }
    val firstRowIds = firstRowDistroOrder.toSet()
    val firstRow = firstRowDistroOrder.mapNotNull { byId[it] }
    val knownRest = knownPickerDistros.mapNotNull { byId[it.id] }.filter { it.id !in firstRowIds }
    val knownIds = firstRowIds + knownRest.map { it.id }.toSet()
    val unknownRest = options.filter { it.id !in knownIds }
    return firstRow to (knownRest + unknownRest)
}

/**
 * Total physical RAM in megabytes via [ActivityManager.MemoryInfo.totalMem].
 * Returns 0 if the service is unavailable.
 */
internal fun deviceTotalRamMb(context: Context): Long {
    return try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return 0L
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(0L)
    } catch (_: Exception) {
        0L
    }
}

/**
 * Snap Android [totalMem] (often a few hundred MB under the OEM label) to a
 * marketed phone RAM class: 4, 6, 8, 12, or 16 GB.
 *
 * Midpoints between classes avoid odd labels like "11 GB" on a 12 GB phone.
 */
internal fun marketedRamGb(totalRamMb: Long): Long {
    if (totalRamMb <= 0L) return 0L
    val gb = totalRamMb / 1024.0
    return when {
        gb < 5.0 -> 4L
        gb < 7.0 -> 6L
        gb < 10.0 -> 8L
        gb < 14.0 -> 12L
        else -> 16L
    }
}

/**
 * Default distro from total device RAM (marketed class).
 *
 * - 4 GB and 6 GB phones → Alpine
 * - 8 GB and above → Debian
 * Unknown / 0 MB falls back to Alpine.
 */
internal fun recommendedDistroIdForTotalRamMb(totalRamMb: Long): String {
    val marketed = marketedRamGb(totalRamMb)
    return if (marketed in 1L..6L) {
        "alpine"
    } else if (marketed >= 8L) {
        "debian"
    } else {
        "alpine"
    }
}

/** Marketed RAM label for UI (e.g. "12"), or "unknown". */
internal fun approxRamGbLabel(totalRamMb: Long): String {
    val marketed = marketedRamGb(totalRamMb)
    return if (marketed <= 0L) "unknown" else marketed.toString()
}

private fun distroDisplayName(distroId: String): String {
    return knownPickerDistros.find { it.id == distroId }?.name
        ?: distroId.replaceFirstChar { it.uppercase() }
}

/**
 * Title / body / accent for the free-space recommendation card on step 1.
 * Names only the recommended distro (no RAM figure in the UI).
 */
internal fun distroRamRecommendationCopy(
    recommendedId: String,
): Triple<String, String, Color> {
    val name = distroDisplayName(recommendedId)
    val accent = when (recommendedId) {
        "alpine" -> DistroAlpine
        "debian" -> DistroDebian
        else -> Magenta
    }
    return Triple(
        "RECOMMENDED FOR YOUR PHONE",
        "$name is recommended for your phone and has been preselected.",
        accent,
    )
}

/**
 * Prefer [preferredId] when present in [availableIds]; otherwise first available, else [preferredId].
 */
internal fun pickDefaultDistroId(availableIds: List<String>, preferredId: String): String {
    if (availableIds.isEmpty()) return preferredId
    if (preferredId in availableIds) return preferredId
    // If preferred missing, still prefer the other recommended tier when present
    val fallbackRecommended = if (preferredId == "alpine") "debian" else "alpine"
    if (fallbackRecommended in availableIds) return fallbackRecommended
    return availableIds.first()
}

/**
 * Distro card corner badge.
 * RAM pick → RECOMMENDED; otherwise LIGHT / STABLE / HEAVY.
 */
internal fun distroCardBadgeLabel(
    distroId: String,
    recommendedId: String,
): String {
    if (distroId == recommendedId) return "RECOMMENDED"
    return when (distroId) {
        "alpine", "void" -> "LIGHT"
        "debian", "ubuntu", "fedora", "opensuse", "rocky", "alma" -> "STABLE"
        "archlinux", "arch", "kali", "artix", "manjaro", "opensuse-tumbleweed", "parrot", "gentoo" -> "HEAVY"
        // v6: tiny minimal images (<= ~30 MB tar.gz) are LIGHT
        "wolfi", "chimera", "adelie", "photon", "azurelinux" -> "LIGHT"
        // v6 wave: openwrt rootfs is ~4 MB compressed
        "openwrt" -> "LIGHT"
        // v6: big minimal images (>= ~160 MB tar.gz) are HEAVY
        "nixos", "trisquel", "aosc" -> "HEAVY"
        // v6 wave: big store/rootfs snapshots
        "guix", "slackware", "nixos-full" -> "HEAVY"
        else -> "STABLE"
    }
}

/** Background color for [distroCardBadgeLabel]. */
internal fun distroCardBadgeColor(label: String): Color {
    return when (label) {
        "RECOMMENDED" -> Magenta
        "LIGHT" -> Color(0xFF00838F) // teal — lighter footprint
        "HEAVY" -> Color(0xFFE65100) // deep orange — heavier
        "STABLE" -> Color(0xFF2E7D32) // green
        "SOON" -> Color(0xFF616161) // muted grey — coming soon
        else -> Color(0xFF2E7D32)
    }
}

internal val desktops = listOf(
    DEOption("xfce4", "XFCE", "Fast & standard", R.drawable.ic_xfce, Color(0xFF2EB8E6)),
    DEOption("mate", "MATE", "Classic & stable", R.drawable.ic_mate, Color(0xFF6ABF6A)),
    DEOption("lxqt", "LXQt", "Lightweight Qt", R.drawable.ic_lxqt, Color(0xFF0078D4)),
    DEOption("kde", "KDE Plasma", "Feature-rich", R.drawable.ic_kde, Color(0xFF31a1ff)),
    DEOption("ubuntu-de", "Ubuntu DE", "Native Ubuntu", R.drawable.ic_ubuntu, Color(0xFFE95420)),
    DEOption("hyprland", "Hyprland", "Tiling Wayland", R.drawable.ic_hyprland, Color(0xFF58E1FF)),
)

/**
 * Terminal-only card for catalog mode. The catalog publishes the minimal
 * images with desktop="minimal" which normalizes to app DE id "none" —
 * this card makes that choice visible and selectable.
 */
internal val minimalDesktopOption = DEOption(
    id = "none",
    name = "Minimal",
    desc = "Terminal only • no desktop",
    iconRes = R.drawable.ic_minimal,
    color = Magenta,
)

/**
 * DE cards to show in catalog (prebuilt) mode for a distro: the published
 * desktops for that distro, plus the Minimal card when a minimal image is
 * published. Empty list means the distro has no catalog images at all.
 */
internal fun desktopOptionsForCatalog(catalogIds: List<String>): List<DEOption> {
    val cards = desktops.filter { it.id in catalogIds }
    return if ("none" in catalogIds) cards + minimalDesktopOption else cards
}

internal val windowManagers = listOf(
    DEOption("openbox", "Openbox", "Minimal floating", R.drawable.ic_openbox, Color(0xFF888888)),
    DEOption("awesome", "Awesome", "Configurable", R.drawable.ic_awesome, Color(0xFFFFFFFF)),
    DEOption("i3", "i3WM", "Popular tiling", R.drawable.ic_i3, Color(0xFF4A9D9D)),
    DEOption("ubuntu-wm", "Ubuntu WM", "Native Ubuntu", R.drawable.ic_ubuntu, Color(0xFFE95420))
)

/** SharedPreferences key: when true, install uses live package bootstrap instead of golden image. */
const val PREF_LEGACY_PACKAGE_INSTALL = "legacy_package_install"

/**
 * Session identity option card for the New Container wizard (SESSION IDENTITY).
 * Ids map 1:1 to [ContainerConfig.userType] values.
 */
internal data class IdentityOption(
    val id: String,
    val label: String,
    val desc: String,
    /** Extra hint shown while this option is selected (nullable). */
    val hint: String? = null
)

/**
 * Wizard picker options for the session identity picked at creation time.
 * Order = wizard display order; first entry is the default (sudo mode).
 */
internal val identityOptions: List<IdentityOption> = listOf(
    IdentityOption(
        id = ContainerConfig.USER_TYPE_SUDO,
        label = "Standard user + sudo (recommended)",
        desc = "Session runs as your username with full admin rights through sudo."
    ),
    IdentityOption(
        id = ContainerConfig.USER_TYPE_ROOT,
        label = "Root (full access)",
        desc = "Classic root shell; maximum compatibility with all package managers."
    ),
    IdentityOption(
        id = ContainerConfig.USER_TYPE_USER,
        label = "Restricted user (no sudo)",
        desc = "Least privilege. Software installs are unavailable in this mode.",
        hint = "Uses the Linux user already present in the image"
    ),
)

internal sealed class CatalogUiState {
    data object Loading : CatalogUiState()
    data class Ready(val manifest: ContainerImageCatalog.Manifest) : CatalogUiState()
    data class Error(val message: String) : CatalogUiState()
}
