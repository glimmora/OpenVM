package com.openvm.ui.screens

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HistoryEdu
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.preference.PreferenceManager
import com.openvm.pq.PQCryptoSelfTest
import com.openvm.pq.PQKeyring
import com.openvm.ui.theme.BackgroundDark
import com.openvm.ui.theme.BackgroundLight
import com.openvm.ui.theme.ErrorRed
import com.openvm.ui.theme.SuccessGreen
import com.openvm.ui.theme.TextLightPrimary
import com.openvm.ui.theme.TextLightSecondary
import com.openvm.ui.theme.TextPrimary
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.theme.Yellow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen post-quantum security status (settings-screen pattern).
 *
 * Shows the NIST algorithm self-test (FIPS 203 ML-KEM-768, FIPS 204 ML-DSA-65,
 * FIPS 205 SLH-DSA-128s) and the per-device PQ keyring fingerprint. The
 * self-test and the first-use keyring generation (SLH-DSA keygen) both run off
 * the main thread; failures surface as an inline error card, per project
 * policy (transient system popups are banned for feedback).
 */
@Composable
fun PQSecurityScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Same theme rule as MainScreen: prefs "openvm_theme" (light/dark/system).
    val appTheme = remember {
        try {
            PreferenceManager.getDefaultSharedPreferences(context)
                .getString("openvm_theme", "system") ?: "system"
        } catch (e: Exception) {
            Log.w("PQSecurityScreen", "theme prefs read failed: ${e.message}")
            "system"
        }
    }
    val isDarkTheme = when (appTheme) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }

    val background = if (isDarkTheme) BackgroundDark else BackgroundLight
    val textPrimary = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondary = if (isDarkTheme) TextSecondary else TextLightSecondary
    val dividerColor = settingsRowDividerColor(isDarkTheme)

    var selfTestResult by remember {
        mutableStateOf<PQCryptoSelfTest.Result?>(PQCryptoSelfTest.cached())
    }
    var keyring by remember { mutableStateOf<PQKeyring.PublicKeyring?>(null) }
    var checking by remember { mutableStateOf(true) }
    var running by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }

    // Initial load: reuse the cached self-test result when present (a cold
    // start runs the suite once), plus the device keyring. First-use keyring
    // creation performs SLH-DSA keygen, so it must stay off the main thread.
    LaunchedEffect(Unit) {
        checking = true
        loadError = null
        val cachedResult = selfTestResult
        try {
            val loaded = withContext(Dispatchers.IO) {
                val result = cachedResult ?: PQCryptoSelfTest.run()
                val keys = PQKeyring.forDir(PQKeyring.defaultDir(context.filesDir)).ensureKeys()
                result to keys
            }
            selfTestResult = loaded.first
            keyring = loaded.second
        } catch (t: Throwable) {
            Log.w("PQSecurityScreen", "PQ status load failed: ${t.message}")
            loadError = t.message ?: t.javaClass.simpleName
        }
        checking = false
    }

    fun runSelfTest() {
        if (running) return
        scope.launch {
            running = true
            var error: String? = null
            try {
                selfTestResult = withContext(Dispatchers.IO) { PQCryptoSelfTest.run() }
            } catch (t: Throwable) {
                Log.w("PQSecurityScreen", "self-test failed: ${t.message}")
                error = "Self-test could not run: ${t.message ?: "unknown error"}"
            }
            if (keyring == null) {
                // Retry a failed keyring load here so the button doubles as a
                // recovery path for the initial load error.
                try {
                    keyring = withContext(Dispatchers.IO) {
                        PQKeyring.forDir(PQKeyring.defaultDir(context.filesDir)).ensureKeys()
                    }
                } catch (t: Throwable) {
                    Log.w("PQSecurityScreen", "keyring retry failed: ${t.message}")
                    if (error == null) {
                        error = "Device keyring could not load: ${t.message ?: "unknown error"}"
                    }
                }
            }
            loadError = error
            running = false
        }
    }

    BackHandler { onClose() }

    Box(modifier = Modifier.fillMaxSize()) {
        Surface(modifier = Modifier.fillMaxSize(), color = background) {
            Column(modifier = Modifier.fillMaxSize()) {
                // ── Header (settings-screen pattern) ──
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(background)
                        .statusBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(background)
                            .padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onClose) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Close",
                                tint = textPrimary
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Post-Quantum Security",
                                fontFamily = FontFamily.Default,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary,
                                lineHeight = 22.sp
                            )
                            Text(
                                text = "NIST-standardized cryptography",
                                fontFamily = FontFamily.Default,
                                fontSize = 12.sp,
                                color = textSecondary,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                    HorizontalDivider(thickness = 1.dp, color = dividerColor)
                }

                // ── Body ──
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(background)
                        // Keep content above the system navigation bar
                        // (back / home / recents).
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 16.dp)
                ) {
                    if (loadError != null) {
                        SettingsGroupCard {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Error,
                                    contentDescription = "Error",
                                    tint = ErrorRed,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "Post-quantum status error",
                                        fontFamily = FontFamily.Default,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ErrorRed
                                    )
                                    Text(
                                        text = loadError.orEmpty(),
                                        fontFamily = FontFamily.Default,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                            }
                        }
                    }

                    SettingsSectionLabel("Status")
                    SettingsGroupCard {
                        val result = selfTestResult
                        if (result == null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (checking) {
                                    LinearProgressIndicator(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 12.dp)
                                    )
                                    Text(
                                        text = "Running self-test…",
                                        fontSize = 12.sp,
                                        color = textSecondary
                                    )
                                } else {
                                    Text(
                                        text = "Self-test has not run yet — run it to verify the algorithms on this device.",
                                        fontSize = 12.sp,
                                        color = textSecondary
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (result.ok) {
                                        Icons.Filled.CheckCircle
                                    } else {
                                        Icons.Filled.Error
                                    },
                                    contentDescription = if (result.ok) "OK" else "Failed",
                                    tint = if (result.ok) SuccessGreen else ErrorRed,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (result.ok) {
                                            "All NIST post-quantum algorithms operational"
                                        } else {
                                            "Algorithm self-test failed"
                                        },
                                        fontFamily = FontFamily.Default,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (result.ok) SuccessGreen else ErrorRed
                                    )
                                    Text(
                                        text = "Self-test completed in ${result.durationMs} ms",
                                        fontFamily = FontFamily.Default,
                                        fontSize = 11.sp,
                                        color = textSecondary,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                            result.algorithms.forEachIndexed { index, status ->
                                PQAlgorithmRow(
                                    status = status,
                                    isDarkTheme = isDarkTheme,
                                    showDivider = index < result.algorithms.lastIndex
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = { runSelfTest() },
                            enabled = !running && !checking,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp, bottom = 10.dp)
                        ) {
                            if (running) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            Text(
                                text = if (running) "Running…" else "Run self-test",
                                fontSize = 12.sp,
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }

                    SettingsSectionLabel("Device keyring")
                    SettingsGroupCard {
                        val keys = keyring
                        if (keys == null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (checking) {
                                    LinearProgressIndicator(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 12.dp)
                                    )
                                    Text(
                                        text = "Loading keyring (first use generates keys)…",
                                        fontSize = 12.sp,
                                        color = textSecondary
                                    )
                                } else {
                                    Text(
                                        text = "Device keyring unavailable — run the self-test to retry.",
                                        fontSize = 12.sp,
                                        color = textSecondary
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Key,
                                    contentDescription = null,
                                    tint = textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "ML-KEM-768 public key fingerprint",
                                        fontFamily = FontFamily.Default,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = keys.fingerprint(),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Keyring certificate",
                                        fontFamily = FontFamily.Default,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (keys.keyringCertified) {
                                            "Self-certified with SLH-DSA-128s (FIPS 205)"
                                        } else {
                                            "SLH-DSA certificate missing or invalid"
                                        },
                                        fontFamily = FontFamily.Default,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 1.dp)
                                    )
                                }
                                if (keys.keyringCertified) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(SuccessGreen.copy(alpha = 0.16f))
                                            .border(
                                                1.dp,
                                                SuccessGreen.copy(alpha = 0.45f),
                                                RoundedCornerShape(6.dp)
                                            )
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = "CERTIFIED",
                                            fontFamily = FontFamily.Default,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SuccessGreen,
                                            letterSpacing = 0.06.sp
                                        )
                                    }
                                } else {
                                    Text(
                                        text = "Unverified",
                                        fontFamily = FontFamily.Default,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Yellow
                                    )
                                }
                            }
                        }
                    }

                    SettingsSectionLabel("What post-quantum crypto protects")
                    SettingsGroupCard {
                        PQInfoRow(
                            icon = Icons.Filled.Lock,
                            text = "Install credentials are sealed with ML-KEM-768 + AES-256-GCM",
                            isDarkTheme = isDarkTheme,
                            showDivider = true
                        )
                        PQInfoRow(
                            icon = Icons.Filled.HistoryEdu,
                            text = "Password-protected backups carry an ML-DSA-65 authenticity signature",
                            isDarkTheme = isDarkTheme,
                            showDivider = true
                        )
                        PQInfoRow(
                            icon = Icons.Filled.VerifiedUser,
                            text = "The device keyring is self-certified with SLH-DSA",
                            isDarkTheme = isDarkTheme,
                            showDivider = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PQAlgorithmRow(
    status: PQCryptoSelfTest.AlgorithmStatus,
    isDarkTheme: Boolean,
    showDivider: Boolean
) {
    val purpose = algorithmPurpose(status.standard)
    val title = if (purpose == null) {
        "${status.standard} — ${status.algorithm}"
    } else {
        "${status.standard} — ${status.algorithm} — $purpose"
    }
    val tint = if (status.passed) SuccessGreen else ErrorRed
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (status.passed) Icons.Filled.CheckCircle else Icons.Filled.Error,
                contentDescription = if (status.passed) "PASS" else "FAIL",
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontFamily = FontFamily.Default,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = status.detail,
                    fontFamily = FontFamily.Default,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 14.sp,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (status.passed) "PASS" else "FAIL",
                fontFamily = FontFamily.Default,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = tint
            )
        }
        if (showDivider) {
            HorizontalDivider(thickness = 0.5.dp, color = settingsRowDividerColor(isDarkTheme))
        }
    }
}

/** What each NIST standard protects in OpenVM (algorithm row title suffix). */
private fun algorithmPurpose(standard: String): String? = when (standard) {
    "FIPS 203" -> "credential sealing"
    "FIPS 204" -> "backup signing"
    "FIPS 205" -> "keyring certification"
    else -> null
}

@Composable
private fun PQInfoRow(
    icon: ImageVector,
    text: String,
    isDarkTheme: Boolean,
    showDivider: Boolean
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = text,
                fontFamily = FontFamily.Default,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
        }
        if (showDivider) {
            HorizontalDivider(thickness = 0.5.dp, color = settingsRowDividerColor(isDarkTheme))
        }
    }
}
