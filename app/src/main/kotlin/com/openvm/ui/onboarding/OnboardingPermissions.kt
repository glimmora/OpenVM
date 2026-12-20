package com.openvm.ui.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.TelemetryManager
import com.openvm.ui.utils.performClickHaptic
import com.openvm.ui.utils.performWarningShakeHaptic

/**
 * Copy for the permissions step: notifications keep the session FGS alive.
 * Storage is no longer requested — backups import/export through SAF
 * (Storage Access Framework) pickers.
 */
object OnboardingPermissionCopy {
    const val TITLE = "A couple of permissions"
    const val BODY =
        "Both are optional — but notifications matter a lot for a stable desktop session."

    const val NOTIF_TITLE = "Notifications"
    const val NOTIF_WHY =
        "OpenVM shows a quiet “session running” notification so Android does not kill " +
            "your Linux desktop or terminal when you switch apps. Without this, sessions often die " +
            "in the background."
    const val NOTIF_SKIP_REMINDER =
        "Notifications help keep your Linux session alive in the background. You can enable them later in Settings."
}

/**
 * @return true if POST_NOTIFICATIONS is granted or not required on this API level.
 */
fun isNotificationPermissionGranted(context: android.content.Context): Boolean {
    return TelemetryManager.notificationPermissionStatus(context) != "denied"
}

/**
 * Cards explaining why notification permission is requested during onboarding.
 * The storage card was removed with the all-files-access storage model (SAF
 * needs no permission); [storageGranted] stays in the signature for existing
 * call sites and is intentionally unused.
 */
@Composable
fun OnboardingPermissionCards(
    accentColor: Color,
    textPrimary: Color,
    textSecondary: Color,
    cardBg: Color,
    cardBorder: Color,
    notificationGranted: Boolean,
    @Suppress("UNUSED_PARAMETER") storageGranted: Boolean
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PermissionExplainCard(
            icon = Icons.Default.Notifications,
            title = OnboardingPermissionCopy.NOTIF_TITLE,
            body = OnboardingPermissionCopy.NOTIF_WHY,
            statusLabel = if (notificationGranted) "On" else "Recommended",
            statusOk = notificationGranted,
            accentColor = accentColor,
            textPrimary = textPrimary,
            textSecondary = textSecondary,
            cardBg = cardBg,
            cardBorder = cardBorder
        )
    }
}

@Composable
private fun PermissionExplainCard(
    icon: ImageVector,
    title: String,
    body: String,
    statusLabel: String,
    statusOk: Boolean,
    accentColor: Color,
    textPrimary: Color,
    textSecondary: Color,
    cardBg: Color,
    cardBorder: Color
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
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                color = textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Default,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = statusLabel,
                color = if (statusOk) accentColor else textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Default
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = body,
            color = textSecondary,
            fontSize = 13.sp,
            fontFamily = FontFamily.Default,
            lineHeight = 18.sp
        )
    }
}

/**
 * Drives the optional notification permission request for the onboarding
 * permissions page. Storage is not requested: backups import/export via SAF.
 * Call [requestRecommendedThen] from Agree and continue. Not now declines Terms
 * and stays on onboarding — it does not call [skipWithReminder].
 *
 * @param onContinueAfterAllow called after the system dialog(s) when the user chose
 *   “Agree and continue” (typically finish onboarding + open create container).
 * @param onSkipFinished finish onboarding without creating a container
 *   (legacy skip helper; Not now no longer uses it).
 */
@Composable
fun rememberOnboardingPermissionActions(
    onContinueAfterAllow: () -> Unit,
    onSkipFinished: () -> Unit
): OnboardingPermissionActions {
    val context = LocalContext.current
    val view = LocalView.current
    var notificationGranted by remember {
        mutableStateOf(isNotificationPermissionGranted(context))
    }
    var pendingAfterNotif by remember { mutableStateOf<(() -> Unit)?>(null) }
    // When true, completion uses onContinueAfterAllow; otherwise onSkipFinished.
    var preferCreateContainer by remember { mutableStateOf(false) }
    // Skip reminder shown as a dialog; completion waits for OK (UI policy: no toasts).
    var skipReminderVisible by remember { mutableStateOf(false) }

    fun complete() {
        if (preferCreateContainer) onContinueAfterAllow() else onSkipFinished()
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationGranted = granted || isNotificationPermissionGranted(context)
        val next = pendingAfterNotif
        pendingAfterNotif = null
        next?.invoke()
    }

    fun refresh() {
        notificationGranted = isNotificationPermissionGranted(context)
    }

    if (skipReminderVisible) {
        AlertDialog(
            onDismissRequest = {
                skipReminderVisible = false
                complete()
            },
            title = { Text(OnboardingPermissionCopy.NOTIF_TITLE) },
            text = { Text(OnboardingPermissionCopy.NOTIF_SKIP_REMINDER) },
            confirmButton = {
                TextButton(onClick = {
                    skipReminderVisible = false
                    complete()
                }) {
                    Text("OK")
                }
            }
        )
    }

    return OnboardingPermissionActions(
        notificationGranted = notificationGranted,
        // SAF storage model: no storage permission exists, so nothing to grant.
        storageGranted = false,
        refresh = { refresh() },
        requestRecommendedThen = {
            view.performClickHaptic()
            preferCreateContainer = true
            refresh()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationGranted) {
                pendingAfterNotif = { complete() }
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                complete()
            }
        },
        skipWithReminder = {
            preferCreateContainer = false
            refresh()
            val notifOk = notificationGranted
            if (!notifOk) {
                view.performWarningShakeHaptic()
                skipReminderVisible = true
            } else {
                view.performClickHaptic()
                complete()
            }
        }
    )
}

data class OnboardingPermissionActions(
    val notificationGranted: Boolean,
    /** Legacy storage flag; always false under the SAF storage model. */
    val storageGranted: Boolean,
    val refresh: () -> Unit,
    val requestRecommendedThen: () -> Unit,
    val skipWithReminder: () -> Unit
)
