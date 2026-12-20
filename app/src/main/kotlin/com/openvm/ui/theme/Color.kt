package com.openvm.ui.theme

import androidx.compose.ui.graphics.Color

// ── Primary Brand Colors (Aurora: indigo-violet core) ───────────────
// Legacy token names kept; values are now the Aurora brand ramp.
val Cyan = Color(0xFF8B7CFF)
val CyanDark = Color(0xFF5B4FD8)
val CyanLight = Color(0xFFC9C0FF)
val CyanAlpha20 = Color(0x338B7CFF)
val PrimaryBlue = Color(0xFF7C6CFF)

// ── Accent Colors ───────────────────────────────────────────────────
val Magenta = Color(0xFF7C6CFF)
val Yellow = Color(0xFFFFB454)
val YellowAlpha20 = Color(0x33FFB454)
val Red = Color(0xFFFF5252)
val RedAlpha15 = Color(0x26FF5252)
val RedClose = Color(0xFFFF3B30)
val InstallBlue = Color(0xFF9C8CFF)

// ── Distro Accent Colors ────────────────────────────────────────────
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

// ── Backgrounds ─────────────────────────────────────────────────────
val BackgroundDark = Color(0xFF101318)
val BackgroundDarker = Color(0xFF0B0E14)
val BackgroundCard = Color(0xFF1A1E28)
val SurfaceDark = Color(0xFF161A24)
val SurfaceElevated = Color(0xFF252B3A)
val BackgroundLight = Color(0xFFF4F5FA)
val BackgroundLightCard = Color(0xFFFFFFFF)
val SurfaceLightElevated = Color(0xFFE9ECF5)
val TerminalBackground = Color(0xFF101216)
val TerminalTabBar = Color(0xFF0D0F14)
val GuiLoadingBg = Color(0xFF14161F)
val GuiKeyBarBg = Color(0xE614161F)

// ── Text Colors ─────────────────────────────────────────────────────
val TextPrimary = Color(0xFFECEEF6)
val TextWhite = Color(0xFFFFFFFF)
val TextSecondary = Color(0xFF99A0B8)
val TextTertiary = Color(0xFF6E7690)
val TextDimmed = Color(0xFF4A5168)
val TextDark = Color(0xFF1B1E2B)
val TextTerminal = Color(0xFFA6ADC2)
val TextMuted = Color(0xFFC3C9DB)

// ── Light Theme Text ────────────────────────────────────────────────
val TextLightPrimary = Color(0xFF1B1E2B)
val TextLightSecondary = Color(0xFF5A6076)

// ── Stroke / Divider Colors ─────────────────────────────────────────
val StrokeDark = Color(0xFF232A3C)
val StrokeLight = Color(0x33FFFFFF)
val DividerLight = Color(0xFFE3E6F0)
val DividerDark = Color(0xFF2A2F40)
val TrackColor = Color(0xFF2E3550)
val IconBgDark = Color(0xFF2A3042)

// ── Status Badge Colors ─────────────────────────────────────────────
val StatusReady = Cyan
val StatusPending = Yellow
val StatusInstalling = InstallBlue

// ── Misc ────────────────────────────────────────────────────────────
val DeviceProgressGray = Color(0xFF454E68)
val Transparent = Color.Transparent
val Black = Color(0xFF000000)

// ── Aurora additions ──────────────────────────────────────────────
/** Deep indigo container tint for brand-tinted surfaces in the dark scheme. */
val PrimaryContainerTint = Color(0xFF3B3373)

/** Dark ink for text placed on filled accent surfaces in light theme. */
val TextOnAccent = Color(0xFF17102E)

// ── Setup / Diagnostics / Account-management additions (reliability overhaul) ──
/** Amber accent used by the setup timeline, variant chips and account sheet. */
val Amber = Color(0xFFFFB454)

/** Success state color (diagnostics checklists, install completion). */
val SuccessGreen = Color(0xFF3FB950)

/** Error state color (failed installs, diagnostics FAIL rows, retry dialogs). */
val ErrorRed = Color(0xFFF85149)

/** Default user-facing accent hex (account sheet fallback + theming).
 *  Aurora indigo — same brand default as SettingsScreen / GlobalSettingsSheet /
 *  MainScreen fallbacks for the "openvm_accent" preference. */
const val DEFAULT_ACCENT_HEX = "#7C6CFF"
