package com.openvm.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.HomeSection
import com.openvm.R
import com.openvm.Screen
import com.openvm.ui.utils.performClickHaptic
import androidx.compose.ui.platform.LocalView

/** One bottom-bar / rail tab (I-04 4-tab navigation). */
data class NavTab(
    val id: String,
    val label: String,
    val iconRes: Int,
    val selected: Boolean,
    val onSelect: () -> Unit
)

/**
 * Bottom navigation for compact screens: Home / Environments / Terminal /
 * Settings. Wide layouts (≥600dp) use [OpenVMNavigationRail] instead.
 */
@Composable
fun OpenVMBottomNavigation(
    tabs: List<NavTab>
) {
    val selectedColor = MaterialTheme.colorScheme.primary
    val unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val view = LocalView.current

    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        tabs.forEach { tab ->
            NavigationBarItem(
                selected = tab.selected,
                onClick = {
                    view.performClickHaptic()
                    tab.onSelect()
                },
                icon = {
                    Icon(
                        painter = painterResource(id = tab.iconRes),
                        contentDescription = tab.label,
                        modifier = Modifier.size(24.dp)
                    )
                },
                label = {
                    Text(
                        text = tab.label,
                        fontFamily = FontFamily.Default,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = selectedColor,
                    selectedTextColor = selectedColor,
                    unselectedIconColor = unselectedColor,
                    unselectedTextColor = unselectedColor,
                    indicatorColor = selectedColor.copy(alpha = 0.15f)
                )
            )
        }
    }
}

/** Left-side rail for ≥600dp layouts — same tabs as the bottom bar. */
@Composable
fun OpenVMNavigationRail(
    tabs: List<NavTab>
) {
    val selectedColor = MaterialTheme.colorScheme.primary
    val unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val view = LocalView.current

    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surface,
        // Standard rail width so sibling content keeps the remaining width.
        modifier = Modifier.width(80.dp)
    ) {
        tabs.forEach { tab ->
            NavigationRailItem(
                selected = tab.selected,
                onClick = {
                    view.performClickHaptic()
                    tab.onSelect()
                },
                icon = {
                    Icon(
                        painter = painterResource(id = tab.iconRes),
                        contentDescription = tab.label,
                        modifier = Modifier.size(24.dp)
                    )
                },
                label = {
                    Text(
                        text = tab.label,
                        fontFamily = FontFamily.Default,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = selectedColor,
                    selectedTextColor = selectedColor,
                    unselectedIconColor = unselectedColor,
                    unselectedTextColor = unselectedColor,
                    indicatorColor = selectedColor.copy(alpha = 0.15f)
                )
            )
        }
    }
}

/**
 * Build the 4 I-04 tabs: Home / Environments / Terminal / Settings.
 * Home and Environments share [Screen.HOME]; the split lives in
 * [HomeSection] so the legacy enum/bridge stays untouched.
 */
fun openVMNavTabs(
    currentScreen: Screen,
    homeSection: HomeSection,
    onHomeSelected: () -> Unit,
    onEnvironmentsSelected: () -> Unit,
    onTerminalSelected: () -> Unit,
    onSettingsSelected: () -> Unit
): List<NavTab> = listOf(
    NavTab(
        id = "home",
        label = "Home",
        iconRes = R.drawable.ic_home,
        selected = currentScreen == Screen.HOME && homeSection == HomeSection.OVERVIEW,
        onSelect = onHomeSelected
    ),
    NavTab(
        id = "environments",
        label = "Environments",
        iconRes = R.drawable.ic_status_trend,
        selected = currentScreen == Screen.HOME && homeSection == HomeSection.ENVIRONMENTS,
        onSelect = onEnvironmentsSelected
    ),
    NavTab(
        id = "terminal",
        label = "Terminal",
        iconRes = R.drawable.ic_minimal,
        selected = currentScreen == Screen.TERMINAL,
        onSelect = onTerminalSelected
    ),
    NavTab(
        id = "settings",
        label = "Settings",
        iconRes = R.drawable.ic_settings_gear,
        selected = currentScreen == Screen.SETTINGS,
        onSelect = onSettingsSelected
    )
)

/**
 * Layout shell that places the tab chrome: NavigationRail on the left for
 * wide (≥600dp) layouts, bottom bar for compact ones. [content] receives
 * the remaining space.
 */
@Composable
fun OpenVMNavScaffold(
    useRail: Boolean,
    showChrome: Boolean,
    tabs: List<NavTab>,
    content: @Composable () -> Unit
) {
    if (useRail) {
        Row(modifier = Modifier.fillMaxSize()) {
            if (showChrome) {
                OpenVMNavigationRail(tabs = tabs)
            }
            Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                content()
            }
        }
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                content()
            }
            if (showChrome) {
                OpenVMBottomNavigation(tabs = tabs)
            }
        }
    }
}
