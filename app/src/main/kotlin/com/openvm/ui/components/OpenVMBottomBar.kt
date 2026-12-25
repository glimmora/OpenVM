package com.openvm.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.Screen
import com.openvm.ui.theme.BackgroundLightCard
import com.openvm.ui.theme.CyanDark
import com.openvm.ui.theme.CyanLight
import com.openvm.ui.theme.DisplayFamily
import com.openvm.ui.theme.DividerLight
import com.openvm.ui.theme.PrimaryBlue
import com.openvm.ui.theme.StrokeDark
import com.openvm.ui.theme.SurfaceElevated
import com.openvm.ui.theme.TextLightSecondary
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.utils.performClickHaptic

/**
 * Aurora floating bottom navigation: an elevated 24dp-radius pill bar with
 * Home + Settings. Replaces the flat upstream NavigationBar look.
 *
 * @param current  screen used to compute selection (HOME / SETTINGS); other
 *                 screens simply show no selection.
 * @param onSelect invoked with the selected [Screen] on item tap.
 * @param visible  false hides the bar entirely (AnimatedVisibility).
 * @param covered  true collapses the bar to a slim, icon-only state — used
 *                 when content (e.g. a sheet) covers the lower part of the
 *                 screen but the bar must stay reachable (coverBottomNav).
 */
@Composable
fun OpenVMBottomBar(
    current: Screen,
    onSelect: (Screen) -> Unit,
    visible: Boolean,
    covered: Boolean,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(animationSpec = tween(180)) +
            slideInVertically(animationSpec = tween(220)) { it / 2 },
        exit = fadeOut(animationSpec = tween(140)) +
            slideOutVertically(animationSpec = tween(180)) { it / 2 }
    ) {
        AuroraBarContent(
            current = current,
            onSelect = onSelect,
            covered = covered
        )
    }
}

@Composable
private fun AuroraBarContent(
    current: Screen,
    onSelect: (Screen) -> Unit,
    covered: Boolean
) {
    val view = LocalView.current
    val darkChrome = MaterialTheme.colorScheme.background.luminance() < 0.5f

    // Bar surface: dark = elevated slate; light = white card.
    val barColor = if (darkChrome) SurfaceElevated else BackgroundLightCard
    val barBorder = if (darkChrome) StrokeDark else DividerLight

    // Slim state: shorter bar, tighter padding, slightly quieter presence.
    val barHeight by animateDpAsState(
        targetValue = if (covered) 48.dp else 62.dp,
        animationSpec = tween(220),
        label = "barHeight"
    )
    // Vertical padding collapses in slim mode so items keep a 48dp touch target.
    val barVerticalPadding by animateDpAsState(
        targetValue = if (covered) 0.dp else 4.dp,
        animationSpec = tween(220),
        label = "barVerticalPadding"
    )
    val barAlpha by animateFloatAsState(
        targetValue = if (covered) 0.92f else 1f,
        animationSpec = tween(220),
        label = "barAlpha"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            // Never overlap the Android system navigation bar (edge-to-edge).
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .shadow(elevation = 10.dp, shape = RoundedCornerShape(24.dp))
                .clip(RoundedCornerShape(24.dp))
                .background(barColor)
                .border(width = 1.dp, color = barBorder, shape = RoundedCornerShape(24.dp))
                .height(barHeight)
                .padding(horizontal = 6.dp, vertical = barVerticalPadding)
                .alpha(barAlpha),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AuroraBarItem(
                label = "Home",
                icon = Icons.Rounded.Home,
                selected = current == Screen.HOME,
                covered = covered,
                onClick = {
                    view.performClickHaptic()
                    onSelect(Screen.HOME)
                }
            )
            AuroraBarItem(
                label = "Settings",
                icon = Icons.Rounded.Settings,
                selected = current == Screen.SETTINGS,
                covered = covered,
                onClick = {
                    view.performClickHaptic()
                    onSelect(Screen.SETTINGS)
                }
            )
        }
    }
}

@Composable
private fun AuroraBarItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    covered: Boolean,
    onClick: () -> Unit
) {
    val darkChrome = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val indicator = if (selected) {
        if (darkChrome) PrimaryBlue.copy(alpha = 0.30f) else PrimaryBlue.copy(alpha = 0.18f)
    } else {
        Color.Transparent
    }
    // Selected: indigo-tinted pill + light indigo content (>= 4.5:1 both themes).
    val contentColor = when {
        selected && darkChrome -> CyanLight
        selected -> CyanDark
        darkChrome -> TextSecondary
        else -> TextLightSecondary
    }
    val horizontalPadding by animateDpAsState(
        targetValue = if (covered) 10.dp else 16.dp,
        animationSpec = tween(220),
        label = "itemPadding"
    )

    Row(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(indicator)
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(22.dp)
        )
        if (!covered) {
            Text(
                text = label,
                color = contentColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = DisplayFamily,
                letterSpacing = 0.1.sp,
                maxLines = 1
            )
        }
    }
}
