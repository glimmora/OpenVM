package com.openvm.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Small chrome pieces kept out of MainScreen.kt (line-limit rule):
 * the Settings-tab install chip and the I-06 clone progress dialog.
 */

/** Thin "install in progress" banner shown on the Settings tab. */
@Composable
fun InstallProgressChip(
    percent: Int,
    onClick: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    val label = if (percent in 0..100) {
        "Install in progress · $percent% · tap to return"
    } else {
        "Install in progress · tap to return"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = accent,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Default
        )
    }
}

/** Indeterminate clone progress dialog (ContainerManager.cloneContainer). */
@Composable
fun CloneProgressDialog(
    environmentName: String
) {
    AlertDialog(
        onDismissRequest = {},
        confirmButton = {},
        title = {
            Text(
                text = "Cloning environment",
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "Copying “$environmentName” — this can take a few minutes.",
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Default
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.surface
    )
}
