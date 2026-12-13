package com.openvm

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.openvm.ui.theme.Cyan
import com.openvm.ui.theme.Red
import com.openvm.ui.theme.Yellow
import com.openvm.ui.utils.performWarningShakeHaptic
import kotlin.math.roundToInt

/**
 * Shared alert-phase ladder for the edge pill (handle colour, accent strip,
 * width). Low-RAM alerts map onto it via [lowRamAsSessionPhase].
 */
enum class SessionLimitPillPhase {
    /** No alert active. */
    None,

    /** Warning colour — dismissible alert chip. */
    Warning,

    /** Stronger colour — chip pinned, always visible. */
    Critical,
}

/** Handle / accent colour for the edge pill at the current phase. */
fun sessionLimitPillColor(phase: SessionLimitPillPhase, default: Color): Color {
    return when (phase) {
        SessionLimitPillPhase.None -> default
        SessionLimitPillPhase.Warning -> Color(0xFF5C4A12).copy(alpha = 0.92f)
        SessionLimitPillPhase.Critical -> Color(0xFF5C1A1A).copy(alpha = 0.92f)
    }
}

/** Grip / accent strip colour for the edge pill. */
fun sessionLimitAccentColor(phase: SessionLimitPillPhase): Color {
    return when (phase) {
        SessionLimitPillPhase.None -> Cyan.copy(alpha = 0.7f)
        SessionLimitPillPhase.Warning -> Yellow
        SessionLimitPillPhase.Critical -> Red
    }
}

/**
 * Popup width in dp for the edge pill (wider when an alert chip is shown).
 */
fun sessionLimitPillWidthDp(
    menuExpanded: Boolean,
    showCountdown: Boolean,
    phase: SessionLimitPillPhase,
): Int {
    if (menuExpanded) return 160
    if (!showCountdown) return 96
    return if (phase == SessionLimitPillPhase.Critical) 188 else 156
}

/**
 * Thin edge handle with optional warning/critical colour and shake.
 * Used as the pill grip next to an alert chip or on its own.
 * Plays a short horizontal shake when [shakeNonce] changes to a positive value.
 */
@Composable
fun SessionAwarePillHandle(
    phase: SessionLimitPillPhase,
    shakeNonce: Int,
    playShake: Boolean,
    onClick: (() -> Unit)? = null,
) {
    val view = LocalView.current
    val defaultPill = com.openvm.ui.theme.SurfaceElevated.copy(alpha = 0.85f)
    val pillColor = sessionLimitPillColor(phase, defaultPill)
    val accent = sessionLimitAccentColor(phase)

    val shakeX = remember { Animatable(0f) }
    LaunchedEffect(shakeNonce, playShake) {
        if (!playShake || shakeNonce <= 0) return@LaunchedEffect
        view.performWarningShakeHaptic()
        val peaks = floatArrayOf(8f, -8f, 6f, -4f, 2f, 0f)
        for (peak in peaks) {
            shakeX.animateTo(
                peak,
                animationSpec = tween(durationMillis = 40),
            )
        }
    }

    val base = Modifier
        .offset { IntOffset(shakeX.value.roundToInt(), 0) }
        .width(16.dp)
        .height(48.dp)
        .shadow(6.dp, RoundedCornerShape(8.dp))
        .clip(RoundedCornerShape(8.dp))
        .background(pillColor)
        .let { if (onClick != null) it.clickable { onClick() } else it }

    Box(modifier = base, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(24.dp)
                .clip(RoundedCornerShape(1.5.dp))
                .background(accent),
        )
    }
}
