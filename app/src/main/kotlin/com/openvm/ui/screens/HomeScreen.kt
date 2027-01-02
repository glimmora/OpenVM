package com.openvm.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.R
import com.openvm.ui.theme.DividerLight
import com.openvm.ui.theme.DisplayFamily
import com.openvm.ui.theme.MonoFamily
import com.openvm.ui.theme.StrokeDark
import com.openvm.ui.theme.TextOnAccent

@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    onAddContainer: () -> Unit,
    containerCards: @Composable () -> Unit,
    hasContainers: Boolean = true,
    /** Sticky package tips above bottom nav; null when dismissed permanently. */
    onShowTips: (() -> Unit)? = null,
    onDismissTips: (() -> Unit)? = null,
    /**
     * Feedback strip in the same slot as tips (only when tips are gone and the
     * user has stopped at least one GUI/terminal session). Null when hidden.
     */
    onShowFeedback: (() -> Unit)? = null,
    onDismissFeedback: (() -> Unit)? = null,
    /** Number of environments for the mission-control header readout (-1 hides). */
    environmentCount: Int = -1,
    /** In-app theme state (openvm_theme pref) — NOT isSystemInDarkTheme(), which
     *  ignores the user's in-app override (wrong chrome when forcing dark/light). */
    isDarkTheme: Boolean = isSystemInDarkTheme(),
    /** Export / import (.ovbk) progress — the actions live on this screen
     *  (card ⋮ menu, Add environment → Import), so the progress does too. */
    backupRestoreRunning: Boolean = false,
    backupRestoreProgress: Float = 0f,
    backupRestoreMessage: String = "",
    /** Opens the full background-operations sheet ("View all" on the ops card). */
    onOpenBackgroundOps: (() -> Unit)? = null
) {
    val scrollState = rememberScrollState()
    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            MissionControlHeader(environmentCount = environmentCount, isDarkTheme = isDarkTheme)
            Spacer(modifier = Modifier.height(12.dp))
            // Newer-release banner (self-contained: checks at most once a day,
            // silent when offline / up to date / dismissed).
            com.openvm.ui.components.UpdateBannerCard(isDarkTheme = isDarkTheme)
            Spacer(modifier = Modifier.height(12.dp))
            if (backupRestoreRunning) {
                BackupRestoreProgressCard(
                    progress = backupRestoreProgress,
                    message = backupRestoreMessage,
                    isDarkTheme = isDarkTheme
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
            // Live background operations (batches that outlive their sheets);
            // renders nothing when nothing is active or resumable.
            if (onOpenBackgroundOps != null) {
                com.openvm.ui.components.BackgroundOpsCard(
                    onOpenSheet = onOpenBackgroundOps,
                    isDarkTheme = isDarkTheme
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
            if (!hasContainers) {
                EmptyHomeState(onAddContainer = onAddContainer, isDarkTheme = isDarkTheme)
            } else {
                // Grid includes the dashed "Add environment" tile as the last cell.
                containerCards()
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        // Fixed above bottom navigation — not on container cards.
        // Tips take priority; feedback reuses the same strip slot once tips are gone.
        // The slot expands/collapses instead of popping, so dismissing never jumps
        // the deck above it.
        AnimatedVisibility(
            visible = onShowTips != null || onShowFeedback != null,
            enter = expandVertically(animationSpec = tween(220)) + fadeIn(animationSpec = tween(180)),
            exit = shrinkVertically(animationSpec = tween(200)) + fadeOut(animationSpec = tween(140))
        ) {
            when {
                onShowTips != null -> {
                    HomeBottomStrip(
                        emoji = "💡",
                        title = "Install apps like Firefox or OpenCode",
                        subtitle = "Tap for distro tips · dismiss anytime",
                        actionLabel = "Tips",
                        onOpen = onShowTips,
                        onDismiss = onDismissTips,
                        dismissContentDescription = "Dismiss tips",
                        isDarkTheme = isDarkTheme
                    )
                }
                onShowFeedback != null -> {
                    HomeBottomStrip(
                        emoji = "⭐",
                        title = "Feedback & suggestions",
                        subtitle = "Rate OpenVM · share ideas · dismiss anytime",
                        actionLabel = "Share",
                        onOpen = onShowFeedback,
                        onDismiss = onDismissFeedback,
                        dismissContentDescription = "Dismiss feedback strip",
                        isDarkTheme = isDarkTheme
                    )
                }
            }
        }
    }
}

/**
 * Mission-control header: brand tick + Chakra Petch title + mono environment
 * readout. Gives Home an instrument-panel identity distinct from card-grid
 * launcher homes.
 */
@Composable
private fun MissionControlHeader(environmentCount: Int, isDarkTheme: Boolean) {
    val accent = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Brand tick: rounded mint block — echoes the launcher mark.
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .background(accent, RoundedCornerShape(6.dp))
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "MISSION CONTROL",
                color = onSurface,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = DisplayFamily,
                letterSpacing = 0.8.sp,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            if (environmentCount >= 0) {
                Text(
                    text = String.format(java.util.Locale.US, "%02d ENV", environmentCount),
                    color = accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFamily,
                    letterSpacing = 0.4.sp,
                    maxLines = 1
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        // Divider: hairline with a mint leader segment.
        Box(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        if (isDarkTheme) StrokeDark else DividerLight
                    )
            )
            Box(
                modifier = Modifier
                    .width(48.dp)
                    .height(2.dp)
                    .background(accent, RoundedCornerShape(1.5.dp))
            )
        }
    }
}

/**
 * Export / import progress strip under the mission-control header. Replaces the
 * old Settings progress bar (the actions moved to the card ⋮ menu and the
 * Add environment chooser).
 */
@Composable
private fun BackupRestoreProgressCard(
    progress: Float,
    message: String,
    isDarkTheme: Boolean
) {
    val accent = MaterialTheme.colorScheme.primary
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                1.dp,
                if (isDarkTheme) StrokeDark else DividerLight,
                RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(
            text = "Export / import in progress",
            color = accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = MonoFamily,
            letterSpacing = 0.3.sp
        )
        Spacer(modifier = Modifier.height(8.dp))
        val fraction = progress.coerceIn(0f, 1f)
        if (fraction > 0f) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth(),
                color = accent,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = accent,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }
        if (message.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = message,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                fontFamily = FontFamily.Default,
                lineHeight = 15.sp
            )
        }
    }
}

@Composable
private fun HomeBottomStrip(
    emoji: String,
    title: String,
    subtitle: String,
    actionLabel: String,
    onOpen: () -> Unit,
    onDismiss: (() -> Unit)?,
    dismissContentDescription: String,
    isDarkTheme: Boolean
) {
    val accent = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.surface
    val border = if (isDarkTheme) StrokeDark else DividerLight

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(surface)
            .clickable(onClick = onOpen)
            .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Accent edge replaces the old full border — quieter, more instrument-like.
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(30.dp)
                .background(accent, RoundedCornerShape(1.5.dp))
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(text = emoji, fontSize = 18.sp)
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = DisplayFamily,
                letterSpacing = 0.1.sp,
                maxLines = 1
            )
            Text(
                text = subtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                fontFamily = MonoFamily,
                letterSpacing = 0.1.sp
            )
        }
        Text(
            text = actionLabel.uppercase(),
            color = accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MonoFamily,
            letterSpacing = 0.4.sp,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
        if (onDismiss != null) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = dismissContentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
    // Hairline separating strip from the deck below.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(border)
    )
}

@Composable
private fun EmptyHomeState(onAddContainer: () -> Unit, isDarkTheme: Boolean) {
    val accentColor = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(accentColor.copy(alpha = 0.14f))
                .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(24.dp)),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(R.drawable.ic_openvm_phosphor),
                contentDescription = "OpenVM",
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(14.dp))
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = "No environments yet",
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = DisplayFamily,
            letterSpacing = 0.2.sp,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = "Install a lightweight Linux desktop or terminal on this device. Create an environment to get started.",
            color = secondary,
            fontSize = 14.sp,
            fontFamily = FontFamily.Default,
            textAlign = TextAlign.Center,
            lineHeight = 20.sp,
            modifier = Modifier.padding(horizontal = 12.dp)
        )

        Spacer(modifier = Modifier.height(28.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, if (isDarkTheme) StrokeDark else DividerLight, RoundedCornerShape(14.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Boot-sequence steps: mono numbering, prompt-style arrows.
            EmptyStep(number = "01", title = "Create", detail = "Pick Debian, Arch, Ubuntu, or Alpine")
            EmptyStep(number = "02", title = "Install", detail = "Needs Wi‑Fi and free storage")
            EmptyStep(number = "03", title = "Launch", detail = "Open desktop or terminal, then install apps")
        }

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = onAddContainer,
            colors = ButtonDefaults.buttonColors(
                containerColor = accentColor,
                contentColor = TextOnAccent
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            Text(
                text = "Create environment",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = DisplayFamily,
                letterSpacing = 0.3.sp
            )
        }
    }
}

@Composable
private fun EmptyStep(number: String, title: String, detail: String) {
    val accent = MaterialTheme.colorScheme.primary
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(accent.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = number,
                color = accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = MonoFamily
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = ">",
                    color = accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFamily
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = DisplayFamily,
                    letterSpacing = 0.15.sp
                )
            }
            Text(
                text = detail,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                fontFamily = FontFamily.Default,
                modifier = Modifier.padding(start = 14.dp)
            )
        }
    }
}
