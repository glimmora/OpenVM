package com.openvm.ui.theme

import android.app.Activity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

private val DarkColorScheme = darkColorScheme(
    primary = PrimaryBlue,
    onPrimary = TextOnAccent,
    primaryContainer = PrimaryContainerTint,
    onPrimaryContainer = CyanLight,
    secondary = Magenta,
    onSecondary = TextWhite,
    secondaryContainer = PrimaryContainerTint,
    onSecondaryContainer = CyanLight,
    tertiary = Amber,
    onTertiary = TextOnAccent,
    background = BackgroundDark,
    onBackground = TextPrimary,
    surface = BackgroundCard,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = TextSecondary,
    surfaceContainer = BackgroundCard,
    surfaceContainerHigh = SurfaceElevated,
    surfaceContainerHighest = SurfaceElevated,
    surfaceContainerLow = SurfaceDark,
    surfaceContainerLowest = BackgroundDarker,
    outline = StrokeDark,
    outlineVariant = DividerDark,
    error = Red,
    onError = TextWhite,
)

/** Light scheme used only for specific bottom sheets (settings) */
val LightColorScheme = lightColorScheme(
    primary = CyanDark,
    onPrimary = TextWhite,
    primaryContainer = Color(0xFFB8F5DD),
    onPrimaryContainer = Color(0xFF02261A),
    secondary = Magenta,
    onSecondary = TextWhite,
    tertiary = Amber,
    onTertiary = TextOnAccent,
    background = BackgroundLight,
    onBackground = TextLightPrimary,
    surface = BackgroundLightCard,
    onSurface = TextLightPrimary,
    surfaceVariant = SurfaceLightElevated,
    onSurfaceVariant = TextLightSecondary,
    surfaceContainer = BackgroundLightCard,
    surfaceContainerHigh = SurfaceLightElevated,
    surfaceContainerHighest = SurfaceLightElevated,
    surfaceContainerLow = SurfaceLightElevated,
    surfaceContainerLowest = BackgroundLight,
    outline = DividerLight,
    outlineVariant = DividerLight,
)

/**
 * Phosphor shape language: soft rounded corners on every surface. The ramp is the
 * single source of truth — extraSmall (chips, badges, key slots), small (icon
 * buttons, inputs, terminal chrome), medium (buttons, settings tiles, wizard
 * tiles), large (dialogs, bottom sheets) and extraLarge (sheet chrome).
 * Container cards sit one step between medium and large (18dp) so the card
 * chassis and the dashed "add environment" tile in the grid stay in lockstep.
 */
val PhosphorShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun OpenVMTheme(
    darkTheme: Boolean = true,
    accentColor: androidx.compose.ui.graphics.Color? = null,
    content: @Composable () -> Unit
) {
    val baseScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val colorScheme = if (accentColor != null) {
        baseScheme.copy(
            primary = accentColor,
            secondary = accentColor,
            primaryContainer = if (darkTheme) PrimaryContainerTint else accentColor.copy(alpha = 0.28f)
        )
    } else {
        baseScheme
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            // Edge-to-edge: do not set statusBarColor (deprecated / no-op on API 35+).
            // Surface background paints under transparent bars; only icon contrast is set here.
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        shapes = PhosphorShapes,
        content = content
    )
}
