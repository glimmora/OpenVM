package com.openvm.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.ContainerConfig
import com.openvm.ui.theme.*

/**
 * Wizard step 3 (prebuilt 4-step wizard) — ACCOUNT.
 *
 * Session identity picker plus the account credentials that provisioning
 * applies inside the guest: the Linux username (default openvm) and an
 * optional password (user + mirrored root credential for sudo/su, applied
 * at install completion, then deleted from device storage).
 *
 * Root identity mode provisions no account at all (sessions run as uid 0),
 * so both credential fields stay hidden there.
 */
@Composable
internal fun AccountStepContent(
    selectedUserType: String,
    onUserTypeSelected: (String) -> Unit,
    username: String,
    onUsernameChanged: (String) -> Unit,
    password: String,
    onPasswordChanged: (String) -> Unit,
    confirmPassword: String,
    onConfirmPasswordChanged: (String) -> Unit,
    usernameError: String?,
    passwordError: String?,
    distroColor: Color
) {
    val scrollState = rememberScrollState()
    val rootMode = selectedUserType == ContainerConfig.USER_TYPE_ROOT
    var passwordVisible by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
    ) {
        Text(
            text = "ACCOUNT",
            color = TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Default,
            letterSpacing = 0.05.sp,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        Text(
            text = "Choose how sessions log in and which account is created " +
                "inside the environment.",
            color = TextSecondary,
            fontSize = 11.sp,
            fontFamily = FontFamily.Default,
            modifier = Modifier.padding(bottom = 14.dp)
        )

        SessionIdentitySection(
            selectedUserType = selectedUserType,
            onUserTypeSelected = onUserTypeSelected,
            accentColor = distroColor,
            modifier = Modifier.padding(bottom = 4.dp)
        )

        if (rootMode) {
            // Root sessions run as uid 0 — no account is provisioned, so
            // there is nothing to customize here.
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Root sessions run as uid 0 inside the container. " +
                        "No separate account is created, so username and " +
                        "password are not used in this mode.",
                    color = TextSecondary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Default,
                    lineHeight = 14.sp,
                    modifier = Modifier.padding(12.dp)
                )
            }
        } else {
            // Custom username — the account created inside the environment.
            OutlinedTextField(
                value = username,
                onValueChange = onUsernameChanged,
                label = { Text("Linux username", fontFamily = FontFamily.Default) },
                supportingText = {
                    Text(
                        text = usernameError
                            ?: "Created for you inside the environment (lowercase).",
                        fontFamily = FontFamily.Default,
                        fontSize = 10.sp,
                        color = if (usernameError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                },
                isError = usernameError != null,
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = FontFamily.Default,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onBackground
                ),
                shape = RoundedCornerShape(8.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = distroColor,
                    unfocusedBorderColor = if (usernameError != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.outline
                    },
                    focusedLabelColor = distroColor,
                    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            )

            // Optional password — applied to the user and the mirrored root
            // credential (sudo/su) by provisioning, then deleted from device
            // storage. Empty keeps the passwordless default.
            OutlinedTextField(
                value = password,
                onValueChange = onPasswordChanged,
                label = { Text("Password (optional)", fontFamily = FontFamily.Default) },
                supportingText = {
                    Text(
                        text = passwordError
                            ?: "Leave empty for no password. Used for sudo/su inside the environment.",
                        fontFamily = FontFamily.Default,
                        fontSize = 10.sp,
                        color = if (passwordError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                },
                isError = passwordError != null,
                singleLine = true,
                visualTransformation = if (passwordVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                        Icon(
                            imageVector = if (passwordVisible) {
                                Icons.Default.VisibilityOff
                            } else {
                                Icons.Default.Visibility
                            },
                            contentDescription = if (passwordVisible) "Hide password" else "Show password"
                        )
                    }
                },
                textStyle = TextStyle(
                    fontFamily = FontFamily.Default,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onBackground
                ),
                shape = RoundedCornerShape(8.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = distroColor,
                    unfocusedBorderColor = if (passwordError != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.outline
                    },
                    focusedLabelColor = distroColor,
                    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            )

            if (password.isNotEmpty()) {
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = onConfirmPasswordChanged,
                    label = { Text("Confirm password", fontFamily = FontFamily.Default) },
                    singleLine = true,
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Default,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onBackground
                    ),
                    shape = RoundedCornerShape(8.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = distroColor,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        focusedLabelColor = distroColor,
                        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 4.dp)
                )
            }
        }

        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp)
        ) {
            Text(
                text = IDENTITY_PROOT_NOTE,
                color = TextSecondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Default,
                lineHeight = 14.sp,
                modifier = Modifier.padding(12.dp)
            )
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}
