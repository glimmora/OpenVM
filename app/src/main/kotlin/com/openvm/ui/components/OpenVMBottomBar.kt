package com.openvm.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.Screen
import com.openvm.ui.theme.BackgroundDarker
import com.openvm.ui.theme.BackgroundLightCard
import com.openvm.ui.theme.DividerDark
import com.openvm.ui.theme.DividerLight
import com.openvm.ui.theme.MonoFamily
import com.openvm.ui.theme.TextLightSecondary
import com.openvm.ui.theme.TextOnAccent
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.utils.performClickHaptic

/**
 * Phosphor "Command Deck" navigation: an edge-to-edge carbon deck with a
 * hairline top edge and softly rounded segment plates. Active segments fill
 * with the mint accent and dark ink (instrument panel feel); mono labels
 * with wide tracking replace the previous rounded-pill bar.
 *
 * @param current  screen used to compute selection (HOME / SETTINGS); other
 *                 screens simply show no selection.
 * @param onSelect invoked with the selected [Screen] on item tap.
 * @param visible  false hides the bar entirely (AnimatedVisibility).
 * @param covered  true collapses the deck to a slim, icon-only state — used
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
        CommandDeckContent(
            current = current,
            onSelect = onSelect,
            covered = covered
        )
    }
}

@Composable
private fun CommandDeckContent(
    current: Screen,
    onSelect: (Screen) -> Unit,
    covered: Boolean
) {
    val view = LocalView.current
    val darkChrome = MaterialTheme.colorScheme.background.luminance() < 0.5f

    // Deck surface: dark = deepest carbon; light = paper card.
    val deckColor = if (darkChrome) BackgroundDarker else BackgroundLightCard
    val hairline = if (darkChrome) DividerDark else DividerLight

    // Slim state: shorter deck, icon-only segments, quieter presence.
    val deckHeight by animateDpAsState(
        targetValue = if (covered) 50.dp else 64.dp,
        animationSpec = tween(220),
        label = "deckHeight"
    )
    val deckAlpha by animateFloatAsState(
        targetValue = if (covered) 0.96f else 1f,
        animationSpec = tween(220),
        label = "deckAlpha"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(deckColor)
    ) {
        // Hairline top edge — the deck reads as part of the chassis.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(hairline)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // Deck paints under the gesture/nav-bar area; segments clear it.
                .navigationBarsPadding()
                .height(deckHeight)
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .alpha(deckAlpha),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DeckSegment(
                label = "HOME",
                icon = Icons.Rounded.Home,
                selected = current == Screen.HOME,
                darkChrome = darkChrome,
                covered = covered,
                modifier = Modifier.weight(1f),
                onClick = {
                    view.performClickHaptic()
                    onSelect(Screen.HOME)
                }
            )
            DeckSegment(
                label = "SETTINGS",
                icon = Icons.Rounded.Settings,
                selected = current == Screen.SETTINGS,
                darkChrome = darkChrome,
                covered = covered,
                modifier = Modifier.weight(1f),
                onClick = {
                    view.performClickHaptic()
                    onSelect(Screen.SETTINGS)
                }
            )
        }
    }
}

@Composable
private fun DeckSegment(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    darkChrome: Boolean,
    covered: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    // Segment plate: active = mint fill + dark ink; inactive = transparent.
    val plate by animateColorAsState(
        targetValue = if (selected) accent else Color.Transparent,
        animationSpec = tween(200),
        label = "plate"
    )
    val contentColor = when {
        selected -> TextOnAccent
        darkChrome -> TextSecondary
        else -> TextLightSecondary
    }
    // Rounded plate rides the small step of the Phosphor shape ramp.
    val horizontalPadding by animateDpAsState(
        targetValue = if (covered) 10.dp else 14.dp,
        animationSpec = tween(220),
        label = "segmentPadding"
    )

    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(plate)
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(20.dp)
        )
        if (!covered) {
            Text(
                text = label,
                color = contentColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = MonoFamily,
                letterSpacing = 0.6.sp,
                maxLines = 1
            )
        }
    }
}
