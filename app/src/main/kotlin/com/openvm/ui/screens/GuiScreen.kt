package com.openvm.ui.screens

import android.content.Context
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.openvm.R
import com.openvm.ui.components.GuiFirstRunCoachOverlay
import com.openvm.ui.components.GuiFirstRunCoachPrefs
import com.openvm.ui.components.SpecialKeysBar
import com.openvm.ui.components.specialKeysBarHeightDp
import com.openvm.ui.components.specialKeysBarRows
import com.openvm.ui.theme.Amber
import com.openvm.ui.theme.Black
import com.openvm.ui.theme.Cyan
import com.openvm.ui.theme.CyanDark
import com.openvm.ui.theme.CyanLight
import com.openvm.ui.theme.DividerDark
import com.openvm.ui.theme.DisplayFamily
import com.openvm.ui.theme.GuiKeyBarBg
import com.openvm.ui.theme.GuiLoadingBg
import com.openvm.ui.theme.PrimaryContainerTint
import com.openvm.ui.theme.SurfaceElevated
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.utils.performLightHaptic
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val FAB_PREFS = "gui_fab_pos_v3"

private fun saveButtonPosition(context: Context, xRatio: Float, yRatio: Float) {
    context.getSharedPreferences(FAB_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putFloat("xr", xRatio)
        .putFloat("yr", yRatio)
        .apply()
}

private fun loadButtonPosition(context: Context): Pair<Float, Float> {
    val prefs = context.getSharedPreferences(FAB_PREFS, Context.MODE_PRIVATE)
    return prefs.getFloat("xr", -1f) to prefs.getFloat("yr", -1f)
}

/** Height of the single-row SpecialKeysBar (dp); two-row mode is [specialKeysBarHeightDp](2). */
internal const val GUI_KEY_BAR_HEIGHT_DP = 48

/**
 * Fixed extra bottom padding for the display view, on top of the navigation-bar
 * inset padding. The SpecialKeysBar itself is a navigationBarsPadding +
 * [GUI_KEY_BAR_HEIGHT_DP] stack anchored to the screen bottom, so in reseed
 * (resize) mode the display clears the same height (48.dp for one row, 92.dp
 * when Settings → Keyboard → Shortcut bar rows is "2 rows"). In pan mode
 * (reseed off) the display deliberately stays full-height and the key bar
 * overlays it.
 */
internal fun guiDisplayExtraBottomPadding(
    showKeyBar: Boolean,
    reseed: Boolean,
    keyBarRows: Int = 1
): Dp = if (showKeyBar && reseed) specialKeysBarHeightDp(keyBarRows) else 0.dp

@Composable
fun GuiScreen(
    modifier: Modifier = Modifier,
    showLoading: Boolean = false,
    showKeyBar: Boolean = false,
    keyBarBottomPadding: Int = 0,
    showHomeButton: Boolean = false,
    loadingStatusText: String = "Starting desktop",
    loadingRamHint: String? = null,
    onKeyboardToggle: () -> Unit = {},
    onGoHome: () -> Unit = {},
    onKeyPressed: (keyName: String) -> Unit = {},
    lorieViewFactory: ((android.content.Context) -> android.view.View)? = null,
    imeAnchorFactory: ((android.content.Context) -> android.view.View)? = null,
    ctrlActive: Boolean = false,
    altActive: Boolean = false,
    shiftActive: Boolean = false,
    reseed: Boolean = false,
    showFirstRunCoach: Boolean = false,
    onDismissFirstRunCoach: () -> Unit = {}
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    // Shortcut bar layout (Settings → Keyboard): 1 scrollable row or 2 rows.
    val keyBarRows = remember(context) {
        specialKeysBarRows(
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        )
    }
    val keyBarHeight = specialKeysBarHeightDp(keyBarRows)

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(if (reseed) Modifier.imePadding() else Modifier)
            .background(Black)
    ) {
        // LorieView Slot using AndroidView
        if (lorieViewFactory != null) {
            AndroidView(
                factory = lorieViewFactory,
                modifier = Modifier
                    .fillMaxSize()
                    // Never let the desktop render under the Android status bar —
                    // otherwise the XFCE top panel is clipped behind it. Insets are
                    // zero while the default immersive fullscreen hides the bars,
                    // so the full-bleed look there is unchanged.
                    .windowInsetsPadding(WindowInsets.statusBars)
                    // Bottom: clear the navigation bar (gesture / 3-button bar) so
                    // the desktop taskbar/dock is not covered while bars are visible.
                    // This insets padding must stay OUTSIDE the fixed key-bar padding
                    // below: window insets are resolved against the layout position,
                    // so padding first would be credited against the nav-bar inset
                    // (max instead of a sum) and the display would slide under the bar.
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    // Plus the SpecialKeysBar when shown in reseed mode — exactly the
                    // key bar Box stack (navigationBarsPadding + 48.dp), no double
                    // padding: nav inset once + 48.dp once.
                    .padding(bottom = guiDisplayExtraBottomPadding(showKeyBar, reseed, keyBarRows))
            )
        }

        if (imeAnchorFactory != null) {
            AndroidView(
                factory = imeAnchorFactory,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .size(1.dp)
                    .alpha(0f)
            )
        }

        // Draggable floating menu button (hidden-mode strip on right edge)
        if (showHomeButton) {
            DraggableFabMenu(
                modifier = Modifier.fillMaxSize(),
                onKeyboardToggle = onKeyboardToggle,
                onGoHome = onGoHome
            )
        }

        // SpecialKeysBar at bottom with GuiKeyBarBg
        // Uses imePadding() to sit just above the soft keyboard
        if (showKeyBar) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .imePadding()
                    // Above the system navigation bar whenever bars are visible
                    // (zero padding while the default immersive fullscreen is on).
                    .navigationBarsPadding()
            ) {
                SpecialKeysBar(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(keyBarHeight)
                        .background(GuiKeyBarBg),
                    onKeyPressed = onKeyPressed,
                    ctrlActive = ctrlActive,
                    altActive = altActive,
                    shiftActive = shiftActive,
                    rows = keyBarRows
                )
            }
        }

        // Loading Overlay — stays until XFCE/panel is ready (see GuiSessionManager)
        if (showLoading) {
            FancyGuiLoadingOverlay(statusText = loadingStatusText, hintText = loadingRamHint)
        }

        // First-run coach after loading (do not cover boot animation).
        if (showFirstRunCoach && !showLoading) {
            GuiFirstRunCoachOverlay(
                onDismiss = {
                    GuiFirstRunCoachPrefs.markShown(context)
                    onDismissFirstRunCoach()
                }
            )
        }
    }
}

/**
 * Full-screen branded loading animation shown while X11 + desktop (panel) start.
 * Dual rotating arcs, orbiting dots, and a soft pulsing core.
 */
@Composable
fun FancyGuiLoadingOverlay(
    statusText: String,
    modifier: Modifier = Modifier,
    hintText: String? = null,
) {
    val infinite = rememberInfiniteTransition(label = "guiLoad")
    val rotationOuter by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "rotOuter"
    )
    val rotationInner by infinite.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "rotInner"
    )
    val pulse by infinite.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )
    val orbit by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbit"
    )
    val glowAlpha by infinite.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        // Deep mint tint — the retired indigo glow is gone.
                        PrimaryContainerTint,
                        GuiLoadingBg,
                        Color(0xFF070B0A)
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(140.dp)
                    .scale(pulse),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val stroke = 5.dp.toPx()
                    val pad = 10.dp.toPx()
                    val diameter = size.minDimension - pad * 2
                    val topLeft = Offset(pad, pad)
                    val arcSize = Size(diameter, diameter)
                    val cx = size.width / 2f
                    val cy = size.height / 2f

                    // Soft glow disc
                    drawCircle(
                        color = Cyan.copy(alpha = glowAlpha * 0.35f),
                        radius = diameter * 0.28f * pulse,
                        center = Offset(cx, cy)
                    )

                    // Outer arc (clockwise)
                    rotate(rotationOuter, Offset(cx, cy)) {
                        drawArc(
                            color = Cyan,
                            startAngle = -20f,
                            sweepAngle = 110f,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = stroke, cap = StrokeCap.Round)
                        )
                        drawArc(
                            color = CyanDark.copy(alpha = 0.55f),
                            startAngle = 140f,
                            sweepAngle = 70f,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = stroke * 0.7f, cap = StrokeCap.Round)
                        )
                    }

                    // Inner arc (counter-clockwise)
                    val innerPad = pad + 14.dp.toPx()
                    val innerD = size.minDimension - innerPad * 2
                    rotate(rotationInner, Offset(cx, cy)) {
                        drawArc(
                            color = CyanLight,
                            startAngle = 40f,
                            sweepAngle = 130f,
                            useCenter = false,
                            topLeft = Offset(innerPad, innerPad),
                            size = Size(innerD, innerD),
                            style = Stroke(width = stroke * 0.75f, cap = StrokeCap.Round)
                        )
                    }

                    // Orbiting dots
                    val orbitR = diameter * 0.48f
                    for (i in 0 until 3) {
                        val ang = Math.toRadians((orbit + i * 120.0))
                        val dx = cos(ang).toFloat() * orbitR
                        val dy = sin(ang).toFloat() * orbitR
                        drawCircle(
                            color = Cyan.copy(alpha = 0.9f - i * 0.15f),
                            radius = 4.dp.toPx() + i * 0.6f,
                            center = Offset(cx + dx, cy + dy)
                        )
                    }

                    // Core
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(CyanLight, Cyan, CyanDark),
                            center = Offset(cx, cy),
                            radius = 14.dp.toPx()
                        ),
                        radius = 11.dp.toPx(),
                        center = Offset(cx, cy)
                    )
                }
            }

            Spacer(modifier = Modifier.height(28.dp))

            Text(
                text = statusText.ifBlank { "Booting Desktop" },
                color = Cyan,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = DisplayFamily,
                letterSpacing = 0.3.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 28.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "Please wait while the desktop finishes starting",
                color = TextSecondary,
                fontSize = 13.sp,
                fontFamily = FontFamily.Default,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 32.dp)
            )

            if (!hintText.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = hintText,
                    color = Amber.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Default,
                    textAlign = TextAlign.Center,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(horizontal = 36.dp)
                )
            }
        }
    }
}

@Composable
private fun DraggableFabMenu(
    modifier: Modifier = Modifier,
    onKeyboardToggle: () -> Unit,
    onGoHome: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val view = LocalView.current

    var menuExpanded by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier) {
        val screenW = maxWidth
        val screenH = maxHeight
        val touchSlop = with(density) { 8.dp.toPx() }

        // Load or compute relative position (0..1 ratios)
        val saved = remember { loadButtonPosition(context) }
        var xRatio by remember { mutableFloatStateOf(if (saved.first >= 0f) saved.first else 1f) }
        var yRatio by remember { mutableFloatStateOf(if (saved.second >= 0f) saved.second else 0.15f) }

        val screenWPx = with(density) { screenW.toPx() }
        val screenHPx = with(density) { screenH.toPx() }
        val stripW = 16.dp
        val stripH = 48.dp
        val stripWPx = with(density) { stripW.toPx() }
        val stripHPx = with(density) { stripH.toPx() }

        var offsetX by remember {
            mutableFloatStateOf(
                (xRatio * screenWPx - stripWPx).coerceIn(0f, (screenWPx - stripWPx).coerceAtLeast(0f))
            )
        }
        var offsetY by remember {
            mutableFloatStateOf(
                (yRatio * screenHPx - stripHPx / 2f).coerceIn(0f, (screenHPx - stripHPx).coerceAtLeast(0f))
            )
        }

        fun snapToEdge() {
            // Directly move pixel position to nearest edge
            offsetX = if (offsetX + stripWPx / 2f < screenWPx / 2f) {
                0f // snap to left edge
            } else {
                screenWPx - stripWPx // snap to right edge
            }
            // Save as ratio for orientation persistence
            xRatio = if (offsetX < screenWPx / 2f) 0f else 1f
            yRatio = (offsetY + stripHPx / 2f) / screenHPx.coerceAtLeast(1f)
            saveButtonPosition(context, xRatio, yRatio)
        }

        // Absolute pixel offsets go stale on orientation / multi-window resize;
        // re-apply saved ratios so the strip stays on the edge.
        LaunchedEffect(screenWPx, screenHPx) {
            offsetX = if (xRatio < 0.5f) {
                0f
            } else {
                (screenWPx - stripWPx).coerceAtLeast(0f)
            }
            offsetY = (yRatio * screenHPx - stripHPx / 2f)
                .coerceIn(0f, (screenHPx - stripHPx).coerceAtLeast(0f))
        }

        val pillColor = SurfaceElevated.copy(alpha = 0.88f)

        Box(
            modifier = Modifier
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                .width(stripW)
                .height(stripH)
                .shadow(6.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(pillColor)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downX = down.position.x
                        val downY = down.position.y
                        var lastX = downX
                        var lastY = downY
                        var dragging = false
                        down.consume()

                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull() ?: break
                            if (!ch.pressed) {
                                ch.consume()
                                break
                            }
                            val totalDx = ch.position.x - downX
                            val totalDy = ch.position.y - downY
                            if (!dragging && totalDx * totalDx + totalDy * totalDy > touchSlop * touchSlop) {
                                dragging = true
                                menuExpanded = false
                            }
                            if (dragging) {
                                val dx = ch.position.x - lastX
                                val dy = ch.position.y - lastY
                                lastX = ch.position.x
                                lastY = ch.position.y
                                offsetX = (offsetX + dx).coerceIn(0f, screenWPx - stripWPx)
                                offsetY = (offsetY + dy).coerceIn(0f, screenHPx - stripHPx)
                                ch.consume()
                            }
                        }

                        if (dragging) snapToEdge() else menuExpanded = !menuExpanded
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(24.dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(Cyan.copy(alpha = 0.7f))
            )
        }

        // Popup menu
        if (menuExpanded) {
            // Backdrop to catch outside taps
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { menuExpanded = false }
            )

            Column(
                modifier = Modifier
                    .offset {
                        val menuX = if (xRatio > 0.5f) {
                            (offsetX - with(density) { 52.dp.toPx() }).roundToInt()
                        } else {
                            (offsetX + stripWPx + with(density) { 4.dp.toPx() }).roundToInt()
                        }
                        IntOffset(
                            menuX,
                            (offsetY - with(density) { 4.dp.toPx() }).roundToInt()
                        )
                    }
                    .width(52.dp)
                    .shadow(8.dp, RoundedCornerShape(10.dp))
                    .clip(RoundedCornerShape(10.dp))
                    .background(SurfaceElevated),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clickable {
                            view.performLightHaptic()
                            menuExpanded = false
                            onKeyboardToggle()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_keyboard),
                        contentDescription = "Keyboard",
                        tint = Cyan,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(DividerDark)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clickable {
                            view.performLightHaptic()
                            menuExpanded = false
                            onGoHome()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_home),
                        contentDescription = "Go Home",
                        tint = Cyan,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}
