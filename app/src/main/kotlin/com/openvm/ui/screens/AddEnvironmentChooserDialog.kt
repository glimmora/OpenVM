package com.openvm.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.ui.theme.DisplayFamily
import com.openvm.ui.theme.MonoFamily
import com.openvm.ui.utils.performClickHaptic

/**
 * "Add environment" chooser: Create new (catalog wizard) or Import (.ovbk
 * backup). Shown from the dashed Add tile, the empty-state button and the
 * onboarding CTA — Import used to live in Settings, it belongs here.
 */
@Composable
internal fun AddEnvironmentChooserDialog(
    onCreateNew: () -> Unit,
    onImport: () -> Unit,
    onDismiss: () -> Unit
) {
    val view = LocalView.current
    val accent = MaterialTheme.colorScheme.primary

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(18.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = "Add environment",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = DisplayFamily
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Start from a published distro image, or bring back an " +
                        "environment you exported earlier.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Default,
                    lineHeight = 16.sp
                )
                AddEnvironmentOption(
                    icon = Icons.Default.Add,
                    title = "Create new",
                    description = "Pick a distro and variant from the image catalog",
                    accent = accent,
                    highlight = true,
                    onClick = {
                        view.performClickHaptic()
                        onCreateNew()
                    }
                )
                AddEnvironmentOption(
                    icon = Icons.Default.UploadFile,
                    title = "Import",
                    description = "Restore an .ovbk export as a new environment",
                    accent = accent,
                    highlight = false,
                    onClick = {
                        view.performClickHaptic()
                        onImport()
                    }
                )
                Text(
                    text = "Exports are made from an environment card's ⋮ menu. " +
                        "Password-protected archives ask for the password on import.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    fontFamily = MonoFamily,
                    lineHeight = 14.sp
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "Cancel",
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Default,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    )
}

@Composable
private fun AddEnvironmentOption(
    icon: ImageVector,
    title: String,
    description: String,
    accent: Color,
    highlight: Boolean,
    onClick: () -> Unit
) {
    val stroke = if (highlight) accent else MaterialTheme.colorScheme.outline
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .then(
                Modifier.border(
                    BorderStroke(if (highlight) 1.5.dp else 1.dp, stroke),
                    RoundedCornerShape(14.dp)
                )
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (highlight) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (highlight) accent else MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = DisplayFamily
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = description,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                fontFamily = FontFamily.Default,
                lineHeight = 15.sp
            )
        }
    }
}
