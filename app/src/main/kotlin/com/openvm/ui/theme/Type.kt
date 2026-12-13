package com.openvm.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.openvm.R

// Body copy stays on the platform sans for comfortable long-form reading.
val MonoFamily = FontFamily.Default

// Aurora display family: Space Grotesk (bundled variable TTF, SIL OFL 1.1).
// The file carries the 'wght' axis: API 29+ resolves FontWeight.Bold to the
// real 700 instance; older platforms render the 400 default with synthetic
// emboldening. res/font/space_grotesk_family.xml exposes the same file to
// XML consumers via android:fontVariationSettings.
val DisplayFamily = FontFamily(
    Font(R.font.space_grotesk, weight = FontWeight.Normal),
    Font(R.font.space_grotesk, weight = FontWeight.Bold)
)

val AppTypography = Typography(
    // Large titles — e.g. "WELCOME_TO_OPENVM"
    headlineLarge = TextStyle(
        fontFamily = DisplayFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        letterSpacing = (-0.2).sp,
        lineHeight = 30.sp,
    ),
    // Section headers — e.g. container names
    titleMedium = TextStyle(
        fontFamily = DisplayFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        letterSpacing = 0.1.sp,
        lineHeight = 22.sp,
    ),
    // Subheadings — e.g. GUI loading status
    titleSmall = TextStyle(
        fontFamily = DisplayFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    // Body — e.g. welcome description text
    bodyMedium = TextStyle(
        fontFamily = MonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    // Small body — e.g. terminal output
    bodySmall = TextStyle(
        fontFamily = MonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    // Labels — e.g. button text, step descriptions
    labelLarge = TextStyle(
        fontFamily = DisplayFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        letterSpacing = 0.1.sp,
    ),
    // Labels medium — e.g. key bar keys, step text
    labelMedium = TextStyle(
        fontFamily = DisplayFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    // Labels small — e.g. section labels, status badges, stats labels
    labelSmall = TextStyle(
        fontFamily = DisplayFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.18.sp,
        lineHeight = 14.sp,
    ),
)
