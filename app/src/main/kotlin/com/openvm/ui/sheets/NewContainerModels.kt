package com.openvm.ui.sheets

import android.app.ActivityManager
import android.content.Context
import androidx.compose.ui.graphics.Color
import com.openvm.R
import com.openvm.ContainerConfig
import com.openvm.ContainerImageCatalog
import com.openvm.InstallCardProgress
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
    DistroOption("omarchy", "Omarchy", "Arch • Hyprland • Wayland", R.drawable.ic_omarchy, DistroOmarchy),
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

/**
 * Every known distro card is visible on the picker again (omarchy included —
 * it gets a real image built from the Arch base + Hyprland).
 */
internal fun distroVisibleOnInstallPicker(distroId: String): Boolean = true

/** Published picker cards plus preview (coming-soon) cards. */
internal fun pickerDistros(): List<DistroOption> =
    (distros + comingSoonDistros).filter { distroVisibleOnInstallPicker(it.id) }

/** Published picker cards plus preview (coming-soon) cards. */
internal val knownPickerDistros: List<DistroOption>
    get() = pickerDistros()

/**
 * Announced distros without a published aarch64 image yet — shown as grayed
 * SOON cards at the end of the flat Distribution list (not selectable) until
 * a golden image appears in the catalog.
 *
 * Empty since v1.12.0: Linux Mint, Tails and BlankOn were dropped from the
 * picker (they ship no official arm64 builds); re-add an id here only once
 * its golden image is published.
 */
internal val comingSoonDistros: List<DistroOption> = emptyList()

/**
 * Catalog / prebuilt picker: a card for EVERY distro with a published image
 * (Alpine + Debian first, the rest in catalog order) — one flat
 * DISTRIBUTION list, no curated top-6 subset and no "More" section.
 */
internal fun catalogInstallableDistros(
    publishedIds: Collection<String>,
): List<DistroOption> {
    val ids = publishedIds.toSet()
    // A published coming-soon id (e.g. once Mint ships arm64) automatically
    // becomes a regular selectable card from the same list.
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
 * Package-family buckets for the Step-1 picker filter chips. Families follow
 * the package manager / lineage, not the vendor: Kali & Parrot are Debian,
 * Manjaro & Omarchy are Arch, Rocky/Alma/CentOS/UBI are RPM.
 */
internal enum class DistroFamily(val label: String) {
    DEBIAN("Debian"),
    ARCH("Arch"),
    RPM("RPM"),
    SUSE("SUSE"),
    ALPINE("Alpine"),
    INDEPENDENT("Independent"),
}

/** Family bucket for a picker distro id (unknown ids are INDEPENDENT). */
internal fun distroFamilyFor(distroId: String): DistroFamily = when (distroId) {
    "debian", "ubuntu", "kali", "parrot", "devuan", "pardus", "trisquel",
    "deepin", "openkylin",
    -> DistroFamily.DEBIAN
    "archlinux", "arch", "manjaro", "omarchy", "artix" -> DistroFamily.ARCH
    "fedora", "rocky", "alma", "centos", "oracle", "ubi", "mageia", "alt",
    "openeuler", "anolis", "tencentos", "amazonlinux", "azurelinux", "photon",
    -> DistroFamily.RPM
    "opensuse", "opensuse-tumbleweed", "suse" -> DistroFamily.SUSE
    "alpine", "wolfi", "chimera", "adelie" -> DistroFamily.ALPINE
    else -> DistroFamily.INDEPENDENT
}

/** Every family that has at least one card in [options], in enum order. */
internal fun availableDistroFamilies(options: List<DistroOption>): List<DistroFamily> {
    val present = options.map { distroFamilyFor(it.id) }.toSet()
    return DistroFamily.entries.filter { it in present }
}

/**
 * Case-insensitive picker search across name, id and description, optionally
 * narrowed to one family. Blank query + null family returns [options] as-is.
 */
internal fun filterDistrosForSearch(
    options: List<DistroOption>,
    query: String,
    family: DistroFamily?,
): List<DistroOption> {
    val q = query.trim().lowercase()
    if (q.isEmpty() && family == null) return options
    return options.filter { opt ->
        val familyOk = family == null || distroFamilyFor(opt.id) == family
        if (!familyOk) {
            false
        } else if (q.isEmpty()) {
            true
        } else {
            opt.name.lowercase().contains(q) ||
                opt.id.lowercase().contains(q) ||
                opt.desc.lowercase().contains(q)
        }
    }
}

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
        "archlinux", "arch", "kali", "artix", "manjaro", "omarchy", "opensuse-tumbleweed", "parrot", "gentoo" -> "HEAVY"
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
    DEOption("cinnamon", "Cinnamon", "GNOME-based desktop", R.drawable.ic_cinnamon, Color(0xFFDC8522)),
    DEOption("lxde", "LXDE", "Very lightweight GTK", R.drawable.ic_lxde, Color(0xFF6C6C6C)),
    DEOption("icewm", "IceWM", "Minimal window manager", R.drawable.ic_icewm, Color(0xFF8FB8D8)),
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

/**
 * Smallest terminal-only ("minimal") image per distro as a ready label
 * ("4 MB"), so the distro cards can show how small a Linux install gets.
 * Distros without a published minimal image are simply absent.
 */
internal fun minimalSizeLabelsForCatalog(
    manifest: ContainerImageCatalog.Manifest
): Map<String, String> {
    val smallest = mutableMapOf<String, Long>()
    for (image in ContainerImageCatalog.imagesForDevice(manifest)) {
        if (image.normalizedDesktop != "none" || image.sizeBytes <= 0) continue
        val distro = image.normalizedDistro
        if (distro.isBlank()) continue
        val current = smallest[distro]
        if (current == null || image.sizeBytes < current) {
            smallest[distro] = image.sizeBytes
        }
    }
    return smallest.mapNotNull { (distro, bytes) ->
        val label = InstallCardProgress.formatDownloadSize(bytes, 0L)
        if (label.isBlank()) null else distro to label
    }.toMap()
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

// ══════════════════════════════════════════════════════════════════════
// 4-step wizard support (I-04): variant metadata, account validation,
// identity modes and review math.
// ══════════════════════════════════════════════════════════════════════

/** One selectable image variant (manifest `desktop` entry) for a distro. */
internal data class VariantOption(
    /** App DE id ("none" for minimal, "xfce4", "mate", …). */
    val id: String,
    /** Human label shown on the chip ("Minimal", "XFCE", …). */
    val label: String,
    /** Short honest description under the label. */
    val desc: String,
    /** Download size label from the manifest (null when unknown). */
    val sizeLabel: String?,
    /** True when the manifest actually publishes this variant. */
    val available: Boolean,
    /** True for the wizard's recommended desktop pick. */
    val recommended: Boolean = false
)

/** Human label for a desktop/variant id consistent with the chips. */
internal fun variantLabelFor(desktopId: String): String = when (desktopId) {
    "none" -> "Minimal"
    "xfce4", "xfce" -> "XFCE"
    "mate" -> "MATE"
    "lxqt" -> "LXQt"
    "kde" -> "KDE Plasma"
    "cinnamon" -> "Cinnamon"
    "lxde" -> "LXDE"
    "icewm" -> "IceWM"
    "i3" -> "i3"
    "openbox" -> "Openbox"
    "ubuntu-de" -> "Ubuntu Desktop"
    "hyprland" -> "Hyprland"
    else -> desktopId.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}

internal fun variantDescFor(desktopId: String): String = when (desktopId) {
    "none" -> "Terminal only · no desktop"
    "xfce4" -> "Light desktop · best on phones"
    "mate" -> "Classic desktop"
    "lxqt" -> "Lightweight Qt desktop"
    "kde" -> "Feature-rich desktop"
    "cinnamon" -> "Modern GNOME-based desktop"
    "lxde" -> "Very lightweight GTK desktop"
    "icewm" -> "Bare window manager · tiny"
    "i3" -> "Tiling window manager"
    "openbox" -> "Floating window manager"
    "ubuntu-de" -> "Native Ubuntu session"
    "hyprland" -> "Tiling Wayland compositor"
    else -> "Desktop environment image"
}

/**
 * Variant chips for a distro: one per manifest `desktop` entry plus the
 * legacy static list (shown disabled when unpublished). Minimal sorts
 * first; the recommended desktop gets a badge.
 */
internal fun variantOptionsForCatalog(
    manifest: ContainerImageCatalog.Manifest?,
    distroId: String
): List<VariantOption> {
    val byDesktop = mutableMapOf<String, Long>()
    if (manifest != null) {
        for (image in ContainerImageCatalog.imagesForDevice(manifest)) {
            if (image.normalizedDistro != ContainerImageCatalog.normalizeDistro(distroId)) continue
            val key = image.normalizedDesktop.ifBlank { "none" }
            val size = image.sizeBytes
            if (size > 0 && (byDesktop[key] == null || size < byDesktop.getValue(key))) {
                byDesktop[key] = size
            } else if (size <= 0 && key !in byDesktop) {
                byDesktop[key] = 0L
            }
        }
    }
    val order = listOf(
        "none", "xfce4", "mate", "lxqt", "kde", "cinnamon", "lxde", "icewm",
        "i3", "openbox", "ubuntu-de", "hyprland"
    )
    val ids = (byDesktop.keys + (desktops.map { it.id } + "none"))
        .distinct()
        .sortedBy { id -> order.indexOf(id).let { if (it >= 0) it else order.size } }
    val recommendedId = ids.firstOrNull { it != "none" && it == "xfce4" && byDesktop[it] != null }
        ?: ids.firstOrNull { it != "none" && byDesktop[it] != null }
    return ids.map { id ->
        val size = byDesktop[id]
        VariantOption(
            id = id,
            label = variantLabelFor(id),
            desc = variantDescFor(id),
            sizeLabel = size?.takeIf { it > 0 }?.let { bytes ->
                InstallCardProgress.formatDownloadSize(bytes, 0L)
            },
            available = size != null,
            recommended = id == recommendedId
        )
    }
}

/** Identity modes for the account step (honest descriptions). */
internal enum class IdentityMode(val id: String) {
    Regular("regular"),
    Root("root"),
    Restricted("restricted");

    companion object {
        fun fromId(id: String?): IdentityMode =
            entries.firstOrNull { it.id == id } ?: Regular
    }
}

internal fun identityTitle(mode: IdentityMode): String = when (mode) {
    IdentityMode.Regular -> "Regular user with sudo (recommended)"
    IdentityMode.Root -> "Root session"
    IdentityMode.Restricted -> "Restricted user (no sudo)"
}

internal fun identityDescription(mode: IdentityMode): String = when (mode) {
    IdentityMode.Regular ->
        "Creates a normal user with sudo. Good default for desktops and app installs."
    IdentityMode.Root ->
        "Starts sessions as root (uid 0 inside PRoot). Easiest for admins, but every " +
            "command runs with full container privileges."
    IdentityMode.Restricted ->
        "Creates a user without sudo. Least container privilege, but package installs " +
            "and system tweaks will not work from this account."
}

/** Honest note under the identity picker (same for every mode). */
internal const val IDENTITY_PROOT_NOTE =
    "Note: privileges here are emulated by PRoot inside the Android app sandbox — " +
        "they separate users inside the container only, not kernel-level isolation. " +
        "Android still sandboxes the whole app."

/** Shells offered in the account step. */
internal val SHELL_CHOICES = listOf("/bin/bash", "/bin/sh", "/bin/zsh")

/** Default wizard username (old builds used "OpenVM"). */
internal const val DEFAULT_WIZARD_USERNAME = "openvm"

/** Max username length enforced by the wizard. */
internal const val USERNAME_MAX_LENGTH = 32

/**
 * Linux username rule used by the account step: starts with a lowercase
 * letter or underscore, then lowercase letters, digits, `_` or `-`.
 */
internal fun isValidLinuxUsername(value: String): Boolean {
    if (value.isEmpty() || value.length > USERNAME_MAX_LENGTH) return false
    if (!value[0].isLowerCase() && value[0] != '_') return false
    return value.all { it.isLowerCase() || it.isDigit() || it == '_' || it == '-' }
}

/** Live username error or null while valid/empty. */
internal fun usernameValidationError(value: String): String? = when {
    value.isEmpty() -> null
    value.length > USERNAME_MAX_LENGTH -> "Max $USERNAME_MAX_LENGTH characters"
    value[0].isDigit() -> "Must start with a letter or _"
    else -> if (isValidLinuxUsername(value)) null else "Only a–z, 0-9, _ and - allowed"
}

/** Basic hostname rule: letters/digits/hyphen, must start/end alphanumeric. */
internal fun isValidHostname(value: String): Boolean {
    if (value.isEmpty()) return true // optional field
    if (value.length > 63) return false
    if (!value[0].isLetterOrDigit() || !value.last().isLetterOrDigit()) return false
    return value.all { it.isLetterOrDigit() || it == '-' }
}
