package com.openvm.ui.onboarding

import android.app.Activity
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openvm.ui.utils.performClickHaptic
import com.openvm.ui.utils.performLightHaptic
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.openvm.BatteryOptimizationHelper
import com.openvm.LegalDocuments
import com.openvm.R
import com.openvm.ui.legal.LegalDocumentScreen
import com.openvm.ui.theme.BackgroundCard
import com.openvm.ui.theme.BackgroundDark
import com.openvm.ui.theme.BackgroundLight
import com.openvm.ui.theme.DisplayFamily
import com.openvm.ui.theme.DividerLight
import com.openvm.ui.theme.PrimaryContainerTint
import com.openvm.ui.theme.StrokeDark
import com.openvm.ui.theme.TextLightPrimary
import com.openvm.ui.theme.TextLightSecondary
import com.openvm.ui.theme.TextOnAccent
import com.openvm.ui.theme.TextPrimary
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.theme.TextTertiary
import com.openvm.ui.theme.TextWhite
import com.openvm.ui.theme.TrackColor
import kotlinx.coroutines.launch

private enum class OnboardingPageKind {
    Standard,
    Expectations,
    Permissions
}

private data class OnboardingPage(
    val emoji: String,
    val title: String,
    val body: String,
    val bullets: List<String> = emptyList(),
    val kind: OnboardingPageKind = OnboardingPageKind.Standard
)

private val pages = listOf(
    OnboardingPage(
        emoji = "",
        title = "Linux on your phone",
        body = "OpenVM runs a full Linux environment on Android — desktop, terminal, and apps — without root."
    ),
    OnboardingPage(
        emoji = "①②③",
        title = "Three quick steps",
        body = "You're only a few taps from a working Linux desktop.",
        bullets = listOf(
            "Create a container (pick a distro)",
            "Install it (needs Wi‑Fi + free storage)",
            "Launch desktop or open terminal"
        )
    ),
    OnboardingPage(
        emoji = "",
        title = "What to expect",
        body = LinuxExpectations.shortBody,
        kind = OnboardingPageKind.Expectations
    ),
    OnboardingPage(
        emoji = "",
        title = OnboardingPermissionCopy.TITLE,
        body = OnboardingPermissionCopy.BODY,
        kind = OnboardingPageKind.Permissions
    )
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnboardingScreen(
    isDarkTheme: Boolean,
    accentColor: Color,
    onFinished: () -> Unit,
    onCreateContainer: () -> Unit
) {
    val pagerState = rememberPagerState(pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    val isLast = pagerState.currentPage == pages.lastIndex
    val currentKind = pages[pagerState.currentPage].kind
    val view = LocalView.current
    val context = LocalContext.current
    var openLegalDocument by remember { mutableStateOf<LegalDocuments.Kind?>(null) }

    fun acceptLegal() {
        LegalDocuments.accept(context)
    }

    val permissionActions = rememberOnboardingPermissionActions(
        onContinueAfterAllow = onCreateContainer,
        onSkipFinished = onFinished
    )

    // Optional battery-optimization exemption (audit I-05): never blocks onboarding.
    var batteryIgnored by remember { mutableStateOf(BatteryOptimizationHelper.isIgnored(context)) }
    var batteryPromptSkipped by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionActions.refresh()
                // Re-check after the user returns from the system exemption dialog.
                batteryIgnored = BatteryOptimizationHelper.isIgnored(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val bg = if (isDarkTheme) BackgroundDark else BackgroundLight
    val textPrimary = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondary = if (isDarkTheme) TextSecondary else TextLightSecondary
    val cardBg = if (isDarkTheme) BackgroundCard else Color.White
    val cardBorder = if (isDarkTheme) StrokeDark else DividerLight
    val dotInactive = if (isDarkTheme) TrackColor else TextTertiary.copy(alpha = 0.4f)

    Dialog(
        onDismissRequest = { /* require explicit finish */ },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = bg
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.18f),
                                PrimaryContainerTint.copy(alpha = 0.08f),
                                Color.Transparent
                            ),
                            start = Offset.Zero,
                            end = Offset.Infinite
                        )
                    )
                    .statusBarsPadding()
                    // Never overlap the Android system navigation bar (edge-to-edge).
                    .navigationBarsPadding()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        if (!isLast) {
                            TextButton(
                                onClick = {
                                    view.performClickHaptic()
                                    scope.launch {
                                        pagerState.animateScrollToPage(pages.lastIndex)
                                    }
                                }
                            ) {
                                Text(
                                    text = "Skip",
                                    color = textSecondary,
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.Default
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.height(48.dp))
                        }
                    }

                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) { page ->
                        OnboardingPageContent(
                            page = pages[page],
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            cardBg = cardBg,
                            cardBorder = cardBorder,
                            accentColor = accentColor,
                            isDarkTheme = isDarkTheme,
                            notificationGranted = permissionActions.notificationGranted,
                            storageGranted = permissionActions.storageGranted,
                            batteryIgnored = batteryIgnored,
                            batteryPromptSkipped = batteryPromptSkipped,
                            onBatteryEnable = {
                                view.performClickHaptic()
                                (context as? Activity)?.let {
                                    BatteryOptimizationHelper.requestExemption(it)
                                }
                            },
                            onBatterySkip = {
                                view.performLightHaptic()
                                batteryPromptSkipped = true
                            }
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        pages.indices.forEach { index ->
                            val selected = pagerState.currentPage == index
                            val width by animateDpAsState(
                                targetValue = if (selected) 24.dp else 8.dp,
                                label = "dotWidth"
                            )
                            val color by animateColorAsState(
                                targetValue = if (selected) accentColor else dotInactive,
                                label = "dotColor"
                            )
                            // 48dp touch target with an 8dp-tall pill indicator inside.
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clickable {
                                        view.performClickHaptic()
                                        scope.launch {
                                            pagerState.animateScrollToPage(index)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .height(8.dp)
                                        .width(width)
                                        .clip(RoundedCornerShape(percent = 50))
                                        .background(color)
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 28.dp)
                    ) {
                        if (currentKind == OnboardingPageKind.Permissions) {
                            OnboardingLegalConsentText(
                                accentColor = accentColor,
                                textPrimary = textPrimary,
                                onOpenTerms = {
                                    view.performClickHaptic()
                                    openLegalDocument = LegalDocuments.Kind.TERMS
                                },
                                onOpenPrivacy = {
                                    view.performClickHaptic()
                                    openLegalDocument = LegalDocuments.Kind.PRIVACY
                                }
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                        Button(
                            onClick = {
                                when {
                                    currentKind == OnboardingPageKind.Permissions -> {
                                        acceptLegal()
                                        // Request recommended permissions, then leave onboarding.
                                        permissionActions.requestRecommendedThen()
                                    }
                                    isLast -> {
                                        acceptLegal()
                                        view.performClickHaptic()
                                        onCreateContainer()
                                    }
                                    else -> {
                                        view.performClickHaptic()
                                        scope.launch {
                                            pagerState.animateScrollToPage(pagerState.currentPage + 1)
                                        }
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = accentColor,
                                contentColor = if (isDarkTheme) TextWhite else TextOnAccent
                            ),
                            shape = RoundedCornerShape(25.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                        ) {
                            Text(
                                text = when {
                                    currentKind == OnboardingPageKind.Permissions ->
                                        LegalDocuments.AGREE_BUTTON
                                    isLast -> "Create environment"
                                    else -> "Next"
                                },
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = DisplayFamily,
                                letterSpacing = 0.1.sp
                            )
                        }

                        if (currentKind == OnboardingPageKind.Permissions || isLast) {
                            TextButton(
                                // Decline Terms and exit onboarding without creating a
                                // container — the user lands on Home and can agree later.
                                onClick = { permissionActions.skipWithReminder() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp)
                            ) {
                                Text(
                                    text = if (currentKind == OnboardingPageKind.Permissions) {
                                        "Not now"
                                    } else {
                                        "I'll explore first"
                                    },
                                    color = textSecondary,
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.Default
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.height(48.dp))
                        }
                    }
                }
                openLegalDocument?.let { kind ->
                    LegalDocumentScreen(
                        kind = kind,
                        isDarkTheme = isDarkTheme,
                        onDismiss = { openLegalDocument = null }
                    )
                }
            }
        }
    }
}

@Composable
private fun OnboardingPageContent(
    page: OnboardingPage,
    textPrimary: Color,
    textSecondary: Color,
    cardBg: Color,
    cardBorder: Color,
    accentColor: Color,
    isDarkTheme: Boolean,
    notificationGranted: Boolean = false,
    storageGranted: Boolean = false,
    batteryIgnored: Boolean = false,
    batteryPromptSkipped: Boolean = false,
    onBatteryEnable: () -> Unit = {},
    onBatterySkip: () -> Unit = {}
) {
    val scroll = rememberScrollState()
    val topAligned = page.kind == OnboardingPageKind.Expectations ||
        page.kind == OnboardingPageKind.Permissions
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = if (topAligned) {
            Arrangement.Top
        } else {
            Arrangement.Center
        }
    ) {
        if (topAligned) {
            Spacer(modifier = Modifier.height(8.dp))
        }

        Box(
            modifier = Modifier
                .padding(bottom = 4.dp)
                .size(if (topAligned) 68.dp else 88.dp)
                .clip(RoundedCornerShape(if (topAligned) 18.dp else 24.dp))
                .background(accentColor.copy(alpha = 0.14f))
                .border(1.dp, accentColor.copy(alpha = 0.32f), RoundedCornerShape(if (topAligned) 18.dp else 24.dp)),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(R.drawable.ic_openvm_aurora),
                contentDescription = null,
                modifier = Modifier
                    .size(if (topAligned) 56.dp else 72.dp)
                    .clip(RoundedCornerShape(if (topAligned) 14.dp else 18.dp))
            )
        }

        if (page.emoji.isNotEmpty()) {
            Spacer(modifier = Modifier.height(28.dp))

            Text(
                text = page.emoji,
                fontSize = 36.sp,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(16.dp))
        } else {
            Spacer(modifier = Modifier.height(if (topAligned) 18.dp else 28.dp))
        }

        Text(
            text = page.title,
            color = textPrimary,
            fontSize = if (topAligned) 22.sp else 24.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = DisplayFamily,
            letterSpacing = (-0.2).sp,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = page.body,
            color = textSecondary,
            fontSize = 15.sp,
            fontFamily = FontFamily.Default,
            textAlign = TextAlign.Center,
            lineHeight = 22.sp,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        when (page.kind) {
            OnboardingPageKind.Expectations -> {
                Spacer(modifier = Modifier.height(20.dp))
                WhatItIsWhatItIsNotCards(
                    accentColor = accentColor,
                    textPrimary = textPrimary,
                    textSecondary = textSecondary,
                    cardBg = cardBg,
                    border = cardBorder,
                    showSweetSpot = true,
                    compact = true
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
            OnboardingPageKind.Permissions -> {
                Spacer(modifier = Modifier.height(18.dp))
                OnboardingPermissionCards(
                    accentColor = accentColor,
                    textPrimary = textPrimary,
                    textSecondary = textSecondary,
                    cardBg = cardBg,
                    cardBorder = cardBorder,
                    notificationGranted = notificationGranted,
                    storageGranted = storageGranted
                )
                Spacer(modifier = Modifier.height(12.dp))
                BatteryOptimizationCard(
                    accentColor = accentColor,
                    textPrimary = textPrimary,
                    textSecondary = textSecondary,
                    cardBg = cardBg,
                    cardBorder = cardBorder,
                    ignored = batteryIgnored,
                    promptSkipped = batteryPromptSkipped,
                    onEnable = onBatteryEnable,
                    onSkip = onBatterySkip
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "On Android 10 and newer, backups and file exports use " +
                            "the system file picker (SAF) — no storage permission is requested.",
                        color = textSecondary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Default,
                        lineHeight = 17.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
            OnboardingPageKind.Standard -> {
                if (page.bullets.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(24.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(cardBg)
                            .border(1.dp, cardBorder, RoundedCornerShape(24.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        page.bullets.forEachIndexed { index, bullet ->
                            Row(verticalAlignment = Alignment.Top) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 2.dp)
                                        .size(32.dp)
                                        .background(accentColor.copy(alpha = 0.12f), CircleShape)
                                        .border(1.5.dp, accentColor.copy(alpha = 0.55f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "${index + 1}",
                                        color = accentColor,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = DisplayFamily
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = bullet,
                                    color = textPrimary,
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.Default,
                                    lineHeight = 20.sp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Optional battery-optimization exemption card (audit I-05).
 *
 * Explains why the exemption keeps Linux sessions alive in the background and
 * offers an "Enable" button (system exemption dialog) plus "Skip" — purely
 * optional, never blocks the onboarding flow. Status re-checks on every
 * ON_RESUME so returning from the system dialog updates the label.
 */
@Composable
private fun BatteryOptimizationCard(
    accentColor: Color,
    textPrimary: Color,
    textSecondary: Color,
    cardBg: Color,
    cardBorder: Color,
    ignored: Boolean,
    promptSkipped: Boolean,
    onEnable: () -> Unit,
    onSkip: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cardBg)
            .border(1.dp, cardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.BatteryChargingFull,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Keep sessions alive in background",
                color = textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Default,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (ignored) "On" else "Optional",
                color = if (ignored) accentColor else textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Default
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Android may pause your Linux desktop or terminal when the screen " +
                "is off. Exempting OpenVM from battery optimization keeps sessions " +
                "running in realtime while you use other apps. You can skip this and " +
                "enable it later in Settings.",
            color = textSecondary,
            fontSize = 13.sp,
            fontFamily = FontFamily.Default,
            lineHeight = 18.sp
        )
        if (!ignored && !promptSkipped) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onEnable,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accentColor,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(38.dp)
                ) {
                    Text(
                        text = "Enable",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Default
                    )
                }
                TextButton(
                    onClick = onSkip,
                    modifier = Modifier.height(38.dp)
                ) {
                    Text(
                        text = "Skip",
                        color = textSecondary,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Default
                    )
                }
            }
        }
    }
}
