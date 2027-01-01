package com.openvm.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.openvm.R

// ════════════════════════════════════════════════════════════════════
//  PHOSPHOR TYPE SYSTEM — v2.0
//  Chakra Petch (squared display) + JetBrains Mono (instrument labels)
//  + platform sans (long-form body). The squared display terminals play
//  against the rounded shape language; the mono labels give every stat
//  and badge a mission-control readout feel.
// ════════════════════════════════════════════════════════════════════

/** Instrument mono: stats, badges, key bars, status readouts, terminal chrome. */
val MonoFamily = FontFamily(
    Font(R.font.jetbrainsmono_regular, weight = FontWeight.Normal),
    Font(R.font.jetbrainsmono_medium, weight = FontWeight.Medium),
    Font(R.font.jetbrainsmono_bold, weight = FontWeight.Bold)
)

/** Phosphor display family: Chakra Petch (SIL OFL 1.1, google/fonts).
 *  Squared-off terminals give the rounded chassis its instrument-panel edge. */
val DisplayFamily = FontFamily(
    Font(R.font.chakrapetch_regular, weight = FontWeight.Normal),
    Font(R.font.chakrapetch_semibold, weight = FontWeight.SemiBold),
    Font(R.font.chakrapetch_bold, weight = FontWeight.Bold)
)

/** Legacy Space Grotesk family kept for XML consumers (space_grotesk_family.xml). */
val LegacyDisplayFamily = FontFamily(
    Font(R.font.space_grotesk, weight = FontWeight.Normal),
    Font(R.font.space_grotesk, weight = FontWeight.Bold)
)

val AppTypography = Typography(
    // Large titles — e.g. "MISSION CONTROL"
    headlineLarge = TextStyle(
        fontFamily = DisplayFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        letterSpacing = 0.2.sp,
        lineHeight = 30.sp,
    ),
    // Section headers — e.g. environment names
    titleMedium = TextStyle(
        fontFamily = DisplayFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        letterSpacing = 0.15.sp,
        lineHeight = 22.sp,
    ),
    // Subheadings — e.g. GUI loading status
    titleSmall = TextStyle(
        fontFamily = DisplayFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        letterSpacing = 0.1.sp,
        lineHeight = 20.sp,
    ),
    // Body — e.g. welcome description text (platform sans for comfort)
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    // Small body — e.g. terminal output
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    // Labels — e.g. button text, step confirmations
    labelLarge = TextStyle(
        fontFamily = DisplayFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        letterSpacing = 0.25.sp,
    ),
    // Labels medium — e.g. key bar keys, step text (mono instrument feel)
    labelMedium = TextStyle(
        fontFamily = MonoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    // Labels small — stats, status badges, section labels (mono + wide tracking)
    labelSmall = TextStyle(
        fontFamily = MonoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.35.sp,
        lineHeight = 14.sp,
    ),
)
