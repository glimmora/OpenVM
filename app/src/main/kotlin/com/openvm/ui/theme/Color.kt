package com.openvm.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

// ════════════════════════════════════════════════════════════════════
//  PHOSPHOR DESIGN SYSTEM — v2.0 (2026-12)
//  Identity: phosphor-mint on carbon. Terminal heritage, mission-
//  control clarity. Deliberately NOT indigo/violet (PocketLinux look
//  is retired); every token below was re-tuned to a green-tinted
//  dark chassis with an electric mint accent.
//  Legacy token names kept so all screens pick the ramp up instantly.
// ════════════════════════════════════════════════════════════════════

// ── Primary Brand Colors (Phosphor: electric mint core) ───────────
val Cyan = Color(0xFF00E5A0) // brand mint — phosphor glow
val CyanDark = Color(0xFF00B882) // pressed / deep mint
val CyanLight = Color(0xFF8CFFD9) // mint tint for on-accent reads
val CyanAlpha20 = Color(0x3300E5A0)
val PrimaryBlue = Color(0xFF2EE6A8) // primary role (kept name, mint value)

// ── Accent Colors ───────────────────────────────────────────────────
val Magenta = Color(0xFFFF6B5E) // coral — destructive/destructive-adjacent
val Yellow = Color(0xFFFFC24B) // solar amber — pending states
val YellowAlpha20 = Color(0x33FFC24B)
val Red = Color(0xFFFF5D55)
val RedAlpha15 = Color(0x26FF5D55)
val RedClose = Color(0xFFFF4438)
val InstallBlue = Color(0xFF2EE6A8) // installing state rides the mint

// ── Distro Accent Colors (distro brand hues — information, not theme) ──
val DistroAlpine = Color(0xFF00E5FF)
val DistroDebian = Color(0xFFD63384)
val DistroUbuntu = Color(0xFFE95420)
val DistroArch = Color(0xFF1793D1)
val DistroKali = Color(0xFF2777FF)
val DistroFedora = Color(0xFF3C6EB4)
val DistroOpenSuse = Color(0xFF73BA25)
val DistroVoid = Color(0xFF478061)
val DistroArtix = Color(0xFF10A0CC)

// v2 catalog expansion (2026-12): brand accents for the added distros.
val DistroManjaro = Color(0xFF35BF5C)
val DistroOmarchy = Color(0xFF3FB950)
val DistroMint = Color(0xFF87CF3E)
val DistroTails = Color(0xFF4A90D9)
val DistroBlankOn = Color(0xFFE23E2B)
val DistroTumbleweed = Color(0xFF73BA25)
val DistroRocky = Color(0xFF10B981)
val DistroAlma = Color(0xFF0B5394)
val DistroParrot = Color(0xFF0FB7DB)
val DistroGentoo = Color(0xFF54487A)

// v6 picker expansion (2026-12): brand accents for the 21 distros whose
// minimal (and some desktop) images shipped in manifest waves v3–v5.
val DistroCentos = Color(0xFF932279)
val DistroOracle = Color(0xFFF80000)
val DistroUbi = Color(0xFFEE0000)
val DistroDevuan = Color(0xFF6C8CD5)
val DistroMageia = Color(0xFF3A6FB0)
val DistroAlt = Color(0xFF1C6AC9)
val DistroPardus = Color(0xFFD35400)
val DistroTrisquel = Color(0xFF0079A9)
val DistroDeepin = Color(0xFF0079FF)
val DistroOpenKylin = Color(0xFF0F8AE8)
val DistroOpenEuler = Color(0xFF002FA7)
val DistroAnolis = Color(0xFF5FB02C)
val DistroTencentos = Color(0xFF0052D9)
val DistroAosc = Color(0xFF3A6188)
val DistroAmazonLinux = Color(0xFFFF9900)
val DistroAzureLinux = Color(0xFF0078D4)
val DistroPhoton = Color(0xFF0091DA)
val DistroNixos = Color(0xFF5277C3)
val DistroChimera = Color(0xFFD64F5D)
val DistroAdelie = Color(0xFF366BF2)
val DistroWolfi = Color(0xFFE445DE)

// v6 wave additions (2026-12): brand accents for the 4 new distro cards.
val DistroGuix = Color(0xFFE8A33D)
val DistroSlackware = Color(0xFF2A5CAA)
val DistroOpenwrt = Color(0xFF005A9C)
val DistroNixosFull = Color(0xFF7EB8E8)

// ── Backgrounds (green-tinted carbon chassis) ──────────────────────
val BackgroundDark = Color(0xFF0B100E)
val BackgroundDarker = Color(0xFF070B0A)
val BackgroundCard = Color(0xFF121917)
val SurfaceDark = Color(0xFF0F1614)
val SurfaceElevated = Color(0xFF1A2421)
val BackgroundLight = Color(0xFFF0F4F2)
val BackgroundLightCard = Color(0xFFFFFFFF)
val SurfaceLightElevated = Color(0xFFE4ECE8)
val TerminalBackground = Color(0xFF0C110F)
val TerminalTabBar = Color(0xFF090D0C)
val GuiLoadingBg = Color(0xFF0D1412)
val GuiKeyBarBg = Color(0xE60D1412)

// ── Text Colors (mint-tinted neutrals) ─────────────────────────────
val TextPrimary = Color(0xFFE9F5EF)
val TextWhite = Color(0xFFFFFFFF)
val TextSecondary = Color(0xFF92A8A0)
val TextTertiary = Color(0xFF66796F)
val TextTerminal = Color(0xFF9FB3A9)
val TextMuted = Color(0xFFC0CFC7)

// ── Light Theme Text ────────────────────────────────────────────────
val TextLightPrimary = Color(0xFF15211C)
val TextLightSecondary = Color(0xFF4E5F58)

// ── Stroke / Divider Colors ─────────────────────────────────────────
val StrokeDark = Color(0xFF203029)
val StrokeLight = Color(0x33FFFFFF)
val DividerLight = Color(0xFFDCE5E0)
val DividerDark = Color(0xFF25332D)
val TrackColor = Color(0xFF223129)
val IconBgDark = Color(0xFF233129)

// ── Status Badge Colors ─────────────────────────────────────────────
val StatusReady = Cyan
val StatusPending = Yellow
val StatusInstalling = InstallBlue

// ── Misc ────────────────────────────────────────────────────────────
val DeviceProgressGray = Color(0xFF3D4B44)
val Transparent = Color.Transparent
val Black = Color(0xFF000000)

// ── Phosphor additions ──────────────────────────────────────────────
/** Deep mint container tint for brand-tinted surfaces in the dark scheme. */
val PrimaryContainerTint = Color(0xFF0D3A2B)

/** Dark ink for text placed on filled accent surfaces (both themes). */
val TextOnAccent = Color(0xFF02261A)

/**
 * Ink for text/icons on an accent-filled surface. Bright accents (the phosphor
 * mint) need dark ink to stay readable; a user-picked dark accent needs white.
 * Keeps every filled button/plate legible in both themes.
 */
fun onAccentInk(accent: Color): Color =
    if (accent.luminance() > 0.5f) TextOnAccent else TextWhite

// ── Setup / Diagnostics / Account-management (reliability overhaul) ──
/** Amber accent used by the setup timeline, variant chips and account sheet. */
val Amber = Color(0xFFFFC24B)

/** Success state color (diagnostics checklists, install completion). */
val SuccessGreen = Color(0xFF3FE081)

/** Error state color (failed installs, diagnostics FAIL rows, retry dialogs). */
val ErrorRed = Color(0xFFFF5D55)

/** Default user-facing accent hex (account sheet fallback + theming).
 *  Phosphor mint — same brand default as SettingsScreen / GlobalSettingsSheet /
 *  MainScreen fallbacks for the "openvm_accent" preference. */
const val DEFAULT_ACCENT_HEX = "#00E5A0"
