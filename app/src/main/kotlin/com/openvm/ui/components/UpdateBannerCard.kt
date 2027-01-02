package com.openvm.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.BuildConfig
import com.openvm.ReleaseChecker
import com.openvm.ui.theme.DividerLight
import com.openvm.ui.theme.MonoFamily
import com.openvm.ui.theme.StrokeDark

/**
 * Home-deck banner for a newer GitHub release (v1.13.0). Self-contained:
 * runs the [ReleaseChecker] on first composition (24h cache, silent on
 * failure) and hides itself when up to date or dismissed for this tag.
 */
@Composable
fun UpdateBannerCard(isDarkTheme: Boolean) {
    val context = LocalContext.current
    var release by remember { mutableStateOf<ReleaseChecker.ReleaseInfo?>(null) }
    var dismissedTag by remember { mutableStateOf<String?>(null) }
    var checked by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences("openvm_update_check", Context.MODE_PRIVATE)
        dismissedTag = prefs.getString(ReleaseChecker.PREF_DISMISSED_TAG, null)
        val info = ReleaseChecker.latestReleaseIfDue(context)
        release = if (info != null &&
            ReleaseChecker.isNewer(BuildConfig.VERSION_NAME, info.tag)
        ) {
            info
        } else {
            null
        }
        checked = true
    }

    val info = release
    if (!checked || info == null || info.tag == dismissedTag) return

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
            .padding(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Filled.Download,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "UPDATE AVAILABLE",
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFamily,
                    letterSpacing = 0.3.sp
                )
                Text(
                    text = "OpenVM ${info.tag} is out — you are on v${BuildConfig.VERSION_NAME}.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Default,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            IconButton(onClick = {
                try {
                    context.getSharedPreferences("openvm_update_check", Context.MODE_PRIVATE)
                        .edit()
                        .putString(ReleaseChecker.PREF_DISMISSED_TAG, info.tag)
                        .apply()
                } catch (_: Exception) {
                }
                dismissedTag = info.tag
            }) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Dismiss update banner",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(accent.copy(alpha = 0.14f))
                .clickable {
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl))
                        )
                    } catch (_: Exception) {
                    }
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Get the APK on GitHub Releases",
                color = accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Default
            )
        }
    }
}
