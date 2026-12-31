package com.openvm.ui.sheets

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.theme.MonoFamily

/**
 * Wizard step 4 — REVIEW.
 *
 * Everything the user chose in one honest summary: distro, variant and its
 * real download size, the estimated on-disk footprint (compressed archive
 * extracts to roughly 4x its download size), and the account details.
 * The "Install" button lives in the wizard footer (NewContainerSheet).
 */
@Composable
internal fun ReviewStepContent(
    distroOption: DistroOption?,
    variantLabel: String,
    downloadSizeLabel: String?,
    downloadSizeBytes: Long,
    username: String,
    displayName: String,
    hostname: String,
    shell: String,
    identityMode: IdentityMode,
    passwordSet: Boolean,
    distroColor: androidx.compose.ui.graphics.Color
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        Text(
            text = "REVIEW",
            color = TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MonoFamily,
            letterSpacing = 0.5.sp,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (distroOption != null) {
                    Image(
                        painter = painterResource(distroOption.iconRes),
                        contentDescription = distroOption.name,
                        modifier = Modifier.size(40.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${distroOption?.name ?: "Linux"} · $variantLabel",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Default
                    )
                    Text(
                        text = buildString {
                            append("Download: ")
                            append(downloadSizeLabel ?: "size from catalog")
                        },
                        color = distroColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Default
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ReviewRow(
                    label = "Estimated disk needed",
                    value = if (downloadSizeBytes > 0) {
                        val approxBytes = downloadSizeBytes * 4
                        "~" + (com.openvm.InstallCardProgress
                            .formatDownloadSize(approxBytes, 0L)) +
                            " (about 4x the download)"
                    } else {
                        "About 4x the download size"
                    }
                )
                ReviewRow(label = "Username", value = username)
                if (displayName.isNotBlank()) {
                    ReviewRow(label = "Display name", value = displayName)
                }
                ReviewRow(
                    label = "Password",
                    value = if (passwordSet) "Custom password" else "Default (change later)"
                )
                ReviewRow(
                    label = "Hostname",
                    value = hostname.ifBlank { "Automatic" }
                )
                ReviewRow(label = "Default shell", value = shell)
                ReviewRow(label = "Identity", value = identityTitle(identityMode))
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = identityDescription(identityMode) + " " +
                    IDENTITY_PROOT_NOTE,
                color = TextSecondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Default,
                lineHeight = 14.sp,
                modifier = Modifier.padding(12.dp)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "Install runs as a foreground service — you can leave the app and " +
                "the download continues. Wi‑Fi is strongly recommended.",
            color = TextSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Default,
            lineHeight = 14.sp,
            modifier = Modifier.padding(bottom = 8.dp)
        )
    }
}

@Composable
private fun ReviewRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = TextSecondary,
            fontSize = 11.sp,
            fontFamily = FontFamily.Default,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Default,
            maxLines = 2
        )
    }
}
