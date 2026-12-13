package com.openvm.ui.sheets

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.openvm.ui.theme.BackgroundDark
import com.openvm.ui.theme.BackgroundLight
import com.openvm.ui.theme.DividerLight
import com.openvm.ui.theme.StrokeDark
import com.openvm.ui.theme.TextLightPrimary
import com.openvm.ui.theme.TextLightSecondary
import com.openvm.ui.theme.TextPrimary
import com.openvm.ui.theme.TextSecondary

/**
 * Clone dialogs for Container Settings:
 *  - [CloneEnvNameDialog] asks for the new environment's display name,
 *  - [CloneProgressDialog] is a compact non-dismissible progress dialog,
 *  - [CloneFailedDialog] surfaces a failed clone with a single OK button.
 *
 * Styling mirrors the ContainerSettingsSheet AlertDialog patterns.
 */

@Composable
fun CloneEnvNameDialog(
    prefillName: String,
    isDarkTheme: Boolean,
    accentColor: Color,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(prefillName) }
    val textPrimary = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondary = if (isDarkTheme) TextSecondary else TextLightSecondary
    val sheetColor = if (isDarkTheme) BackgroundDark else BackgroundLight
    val strokeColor = if (isDarkTheme) StrokeDark else DividerLight

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Clone environment",
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.Bold,
                color = textPrimary
            )
        },
        text = {
            Column {
                Text(
                    text = "The new environment gets a full copy of this rootfs and its settings.",
                    fontFamily = FontFamily.Default,
                    fontSize = 13.sp,
                    color = textSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("New environment name", fontFamily = FontFamily.Default) },
                    textStyle = TextStyle(fontFamily = FontFamily.Default, fontSize = 14.sp, color = textPrimary),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    shape = RoundedCornerShape(8.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accentColor,
                        unfocusedBorderColor = strokeColor,
                        focusedLabelColor = accentColor,
                        unfocusedLabelColor = textSecondary,
                        focusedTextColor = textPrimary,
                        unfocusedTextColor = textPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = Color.White,
                    disabledContainerColor = accentColor.copy(alpha = 0.5f)
                ),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    text = "CLONE",
                    fontFamily = FontFamily.Default,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.05.sp
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "Cancel",
                    fontFamily = FontFamily.Default,
                    color = textSecondary
                )
            }
        },
        containerColor = sheetColor,
        shape = RoundedCornerShape(8.dp)
    )
}

/** Compact, non-dismissible progress dialog shown while the rootfs is copied. */
@Composable
fun CloneProgressDialog(
    percent: Int,
    isDarkTheme: Boolean,
    accentColor: Color,
    onCancel: () -> Unit
) {
    val textPrimary = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondary = if (isDarkTheme) TextSecondary else TextLightSecondary
    val sheetColor = if (isDarkTheme) BackgroundDark else BackgroundLight
    val clamped = percent.coerceIn(0, 100)

    AlertDialog(
        onDismissRequest = { /* Clone progress cannot be dismissed by tapping outside. */ },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false
        ),
        title = {
            Text(
                text = "Cloning environment",
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.Bold,
                color = textPrimary
            )
        },
        text = {
            Column {
                LinearProgressIndicator(
                    progress = { clamped / 100f },
                    modifier = Modifier.fillMaxWidth(),
                    color = accentColor
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = accentColor
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Copying files… $clamped%",
                        fontFamily = FontFamily.Default,
                        fontSize = 13.sp,
                        color = textSecondary
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCancel) {
                Text(
                    text = "Cancel",
                    fontFamily = FontFamily.Default,
                    color = textSecondary
                )
            }
        },
        containerColor = sheetColor,
        shape = RoundedCornerShape(8.dp)
    )
}

/** Single-OK failure dialog matching the sheet's help-dialog pattern. */
@Composable
fun CloneFailedDialog(
    message: String,
    isDarkTheme: Boolean,
    accentColor: Color,
    onOk: () -> Unit
) {
    val textPrimary = if (isDarkTheme) TextPrimary else TextLightPrimary
    val sheetColor = if (isDarkTheme) BackgroundDark else BackgroundLight

    AlertDialog(
        onDismissRequest = onOk,
        title = {
            Text(
                text = "Clone failed",
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.Bold,
                color = textPrimary
            )
        },
        text = {
            Text(
                text = message,
                fontFamily = FontFamily.Default,
                fontSize = 13.sp,
                color = textPrimary
            )
        },
        confirmButton = {
            TextButton(onClick = onOk) {
                Text(
                    text = "OK",
                    fontFamily = FontFamily.Default,
                    color = accentColor
                )
            }
        },
        containerColor = sheetColor,
        shape = RoundedCornerShape(8.dp)
    )
}
