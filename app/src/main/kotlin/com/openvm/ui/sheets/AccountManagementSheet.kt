package com.openvm.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.preference.PreferenceManager
import com.openvm.ContainerConfig
import com.openvm.ContainerManager
import com.openvm.GuestAccountManager
import com.openvm.ui.theme.*
import com.openvm.ui.utils.performClickHaptic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Identity mode options presented by the sheet (I-02).
 *
 * HONESTY: OpenVM runs every guest process inside PRoot under a single Android
 * app UID with NO_NEW_PRIVS. "root", "sudoer" and "restricted" are per-process
 * credential emulation that models a normal Linux account layout — they are
 * NOT kernel-level isolation. The UI must always say so.
 */
private data class IdentityModeOption(
    val id: String,
    val title: String,
    val description: String
)

private val IDENTITY_MODE_OPTIONS = listOf(
    IdentityModeOption(
        id = ContainerConfig.IDENTITY_MODE_SUDOER,
        title = "Regular user with sudo (recommended)",
        description = "Sessions start as the real guest account (su -l). The sudo shim " +
            "elevates back to root via su when needed."
    ),
    IdentityModeOption(
        id = ContainerConfig.IDENTITY_MODE_ROOT,
        title = "Root session",
        description = "Sessions run as emulated root (proot -0). Package tools work " +
            "directly; the prompt shows the guest name."
    ),
    IdentityModeOption(
        id = ContainerConfig.IDENTITY_MODE_RESTRICTED,
        title = "Restricted user (no sudo)",
        description = "Sessions run as uid 1000 with no sudo shim installed, so " +
            "package managers refuse on their own."
    )
)

private const val PROOT_EMULATION_NOTE =
    "Privileges are emulated per process by PRoot inside the Android app sandbox — " +
        "they model normal Linux accounts, they are not kernel-level isolation."

/**
 * Accounts & privilege sheet (I-02, contract called from MainScreen):
 *
 * `AccountManagementSheet(containerId = id, onDismiss = { ... })`
 *
 * Shows the container's default user + privilege mode, the guest user list
 * (root + every uid >= 1000), and manages them through [GuestAccountManager]:
 * add / delete / password / set-default / switch mode. Every mutating action
 * execs inside the guest as (emulated) root through ProotRunner, so all run
 * on Dispatchers.IO with a busy guard; results surface via a dialog and the
 * config/list reload on success.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountManagementSheet(
    containerId: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val containerManager = remember { ContainerManager(context) }

    // Same theme rule as MainScreen: prefs "openvm_theme" (light/dark/system).
    val appTheme = remember {
        try {
            PreferenceManager.getDefaultSharedPreferences(context)
                .getString("openvm_theme", "system") ?: "system"
        } catch (_: Exception) {
            "system"
        }
    }
    val isDarkTheme = when (appTheme) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val textPrimaryColor = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondaryColor = if (isDarkTheme) TextSecondary else TextLightSecondary
    val dividerColor = if (isDarkTheme) DividerDark else DividerLight
    val backgroundSheetColor = if (isDarkTheme) BackgroundDark else BackgroundLight
    val strokeColor = if (isDarkTheme) StrokeDark else DividerLight
    val rowBg = if (isDarkTheme) Color(0xFF16181D) else BackgroundLightCard

    val defaultPrefs = remember { PreferenceManager.getDefaultSharedPreferences(context) }
    val accentColor = remember {
        val hex = defaultPrefs.getString("openvm_accent", DEFAULT_ACCENT_HEX)
            ?: DEFAULT_ACCENT_HEX
        try {
            Color(android.graphics.Color.parseColor(hex))
        } catch (_: Exception) {
            Amber
        }
    }

    var config by remember { mutableStateOf<ContainerConfig?>(null) }
    var users by remember { mutableStateOf<List<GuestAccountManager.GuestUser>>(emptyList()) }
    var rootPwState by remember { mutableStateOf("missing") }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }

    var showAddUser by remember { mutableStateOf(false) }
    var passwordTarget by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<GuestAccountManager.GuestUser?>(null) }
    // Action result (success or error) shown as a dialog (UI policy: no snackbars).
    var actionResult by remember { mutableStateOf<String?>(null) }

    val normalizedMode = GuestAccountManager.identityModeFor(config)
    val defaultUser = config?.defaultUser

    fun reload() {
        scope.launch {
            loading = true
            val data = withContext(Dispatchers.IO) {
                try {
                    Triple(
                        containerManager.getContainer(containerId),
                        GuestAccountManager.listUsers(context, containerId),
                        GuestAccountManager.rootPasswordState(
                            File(containerManager.getContainerRootfsPath(containerId))
                        )
                    )
                } catch (_: Throwable) {
                    null
                }
            }
            if (data != null) {
                config = data.first
                users = data.second
                rootPwState = data.third
            }
            loading = false
        }
    }

    /** Run one [GuestAccountManager] action on IO; dialog the result; reload on success. */
    fun runAction(block: suspend () -> GuestAccountManager.AccountResult) {
        if (busy) return
        busy = true
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { block() }
            } catch (t: Throwable) {
                GuestAccountManager.AccountResult(ok = false, message = t.message ?: "Unexpected error")
            }
            busy = false
            actionResult = buildString {
                append(if (result.ok) "✓ " else "! ")
                append(result.message)
                if (result.ok && result.degraded) append(" (partially succeeded)")
            }
            if (result.ok) reload()
        }
    }

    LaunchedEffect(containerId) { reload() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = backgroundSheetColor,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight()
                    .heightIn(min = 320.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // Drag handle to match the other sheets
                Box(
                    modifier = Modifier
                        .width(40.dp)
                        .height(4.dp)
                        .background(dividerColor, shape = RoundedCornerShape(2.dp))
                        .align(Alignment.CenterHorizontally)
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "ACCOUNTS & PRIVILEGE",
                    fontFamily = FontFamily.Default,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = textSecondaryColor,
                    letterSpacing = 0.05.sp
                )

                if (loading) {
                    Spacer(modifier = Modifier.height(12.dp))
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = accentColor
                    )
                }

                val cfg = config
                if (cfg == null && !loading) {
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Container not found — it may have been deleted.",
                        fontFamily = FontFamily.Default,
                        fontSize = 13.sp,
                        color = textPrimaryColor,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Close", fontFamily = FontFamily.Default)
                    }
                } else if (cfg != null) {
                    Spacer(modifier = Modifier.height(12.dp))

                    // ── Summary card ─────────────────────────────────────────
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(rowBg)
                            .border(1.dp, strokeColor, RoundedCornerShape(10.dp))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = cfg.name,
                            fontFamily = FontFamily.Default,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimaryColor
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Default session user: ${defaultUser ?: "root (Root mode)"}",
                            fontFamily = FontFamily.Default,
                            fontSize = 12.sp,
                            color = textSecondaryColor
                        )
                        Text(
                            text = "Current mode: ${IDENTITY_MODE_OPTIONS.first { it.id == normalizedMode }.title}",
                            fontFamily = FontFamily.Default,
                            fontSize = 12.sp,
                            color = textSecondaryColor
                        )
                        if (normalizedMode != ContainerConfig.IDENTITY_MODE_ROOT &&
                            !cfg.accountProvisioned
                        ) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "The real guest account has not been created yet — " +
                                    "it is provisioned automatically on the next session start.",
                                fontFamily = FontFamily.Default,
                                fontSize = 11.sp,
                                color = Yellow
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(thickness = 1.dp, color = dividerColor)
                    Spacer(modifier = Modifier.height(12.dp))

                    // ── Privilege mode ────────────────────────────────────────
                    Text(
                        text = "PRIVILEGE MODE",
                        fontFamily = FontFamily.Default,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        letterSpacing = 0.1.sp,
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                    Text(
                        text = PROOT_EMULATION_NOTE,
                        fontFamily = FontFamily.Default,
                        fontSize = 11.sp,
                        color = textSecondaryColor,
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                    IDENTITY_MODE_OPTIONS.forEach { option ->
                        val selected = option.id == normalizedMode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) accentColor.copy(alpha = 0.12f) else rowBg)
                                .border(
                                    1.dp,
                                    if (selected) accentColor.copy(alpha = 0.6f) else strokeColor,
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable(enabled = !busy && !selected) {
                                    view.performClickHaptic()
                                    runAction {
                                        GuestAccountManager.changeIdentityMode(
                                            context, containerId, option.id
                                        ) { line ->
                                            android.util.Log.d("AccountManagementSheet", line)
                                        }
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = null, // Row handles the tap
                                enabled = !busy,
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = accentColor,
                                    unselectedColor = textSecondaryColor
                                )
                            )
                            Column(modifier = Modifier.padding(start = 6.dp)) {
                                Text(
                                    text = option.title,
                                    fontFamily = FontFamily.Default,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) textPrimaryColor else textSecondaryColor
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = option.description,
                                    fontFamily = FontFamily.Default,
                                    fontSize = 11.sp,
                                    color = textSecondaryColor
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    Text(
                        text = "Mode changes apply to new sessions.",
                        fontFamily = FontFamily.Default,
                        fontSize = 10.sp,
                        color = textSecondaryColor,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(thickness = 1.dp, color = dividerColor)
                    Spacer(modifier = Modifier.height(12.dp))

                    // ── Guest users ───────────────────────────────────────────
                    Text(
                        text = "GUEST USERS",
                        fontFamily = FontFamily.Default,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        letterSpacing = 0.1.sp,
                        modifier = Modifier.padding(bottom = 10.dp)
                    )

                    if (users.isEmpty()) {
                        Text(
                            text = if (loading) {
                                "Loading accounts…"
                            } else {
                                "No guest accounts found. Start a session once to " +
                                    "provision the default account."
                            },
                            fontFamily = FontFamily.Default,
                            fontSize = 12.sp,
                            color = textSecondaryColor,
                            modifier = Modifier.padding(bottom = 12.dp)
                        )
                    }

                    users.forEach { user ->
                        val isDefault = defaultUser != null && user.name == defaultUser
                        val isRoot = user.uid == 0
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(rowBg)
                                .border(
                                    1.dp,
                                    if (isDefault) accentColor.copy(alpha = 0.6f) else strokeColor,
                                    RoundedCornerShape(10.dp)
                                )
                                .padding(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = user.name,
                                    fontFamily = FontFamily.Default,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimaryColor
                                )
                                if (isDefault) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "DEFAULT",
                                        fontFamily = FontFamily.Default,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = accentColor,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(accentColor.copy(alpha = 0.16f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                Text(
                                    text = "uid ${user.uid}",
                                    fontFamily = FontFamily.Default,
                                    fontSize = 11.sp,
                                    color = textSecondaryColor
                                )
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = if (isRoot) {
                                    "root password: ${rootPwLabel(rootPwState)}"
                                } else {
                                    val groups = if (user.groups.isEmpty()) "" else "  groups: ${user.groups.joinToString(",")}"
                                    "${user.home}  shell: ${user.shell}$groups"
                                },
                                fontFamily = FontFamily.Default,
                                fontSize = 11.sp,
                                color = textSecondaryColor
                            )
                            if (!isRoot) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Row {
                                    if (!isDefault) {
                                        TextButton(
                                            onClick = {
                                                view.performClickHaptic()
                                                runAction {
                                                    GuestAccountManager.changeDefaultUser(
                                                        context, containerId, user.name
                                                    ) { line ->
                                                        android.util.Log.d("AccountManagementSheet", line)
                                                    }
                                                }
                                            },
                                            enabled = !busy,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text("Set default", fontFamily = FontFamily.Default, fontSize = 11.sp)
                                        }
                                    }
                                    TextButton(
                                        onClick = {
                                            view.performClickHaptic()
                                            passwordTarget = user.name
                                        },
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                    ) {
                                        Text("Password", fontFamily = FontFamily.Default, fontSize = 11.sp)
                                    }
                                    if (!isDefault) {
                                        TextButton(
                                            onClick = {
                                                view.performClickHaptic()
                                                deleteTarget = user
                                            },
                                            enabled = !busy,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text(
                                                "Delete",
                                                fontFamily = FontFamily.Default,
                                                fontSize = 11.sp,
                                                color = RedClose
                                            )
                                        }
                                    }
                                }
                            } else {
                                Spacer(modifier = Modifier.height(8.dp))
                                TextButton(
                                    onClick = {
                                        view.performClickHaptic()
                                        passwordTarget = "root"
                                    },
                                    enabled = !busy,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text("Password", fontFamily = FontFamily.Default, fontSize = 11.sp)
                                }
                                Text(
                                    text = "Root sessions use the Root mode; the root password " +
                                        "also unlocks su/sudo elevation in the other modes.",
                                    fontFamily = FontFamily.Default,
                                    fontSize = 10.sp,
                                    color = textSecondaryColor
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                view.performClickHaptic()
                                showAddUser = true
                            },
                            enabled = !busy && !loading,
                            colors = ButtonDefaults.buttonColors(containerColor = accentColor),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                if (busy) "Working…" else "Add user",
                                fontFamily = FontFamily.Default,
                                color = Color(0xFF14161B)
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                view.performClickHaptic()
                                reload()
                            },
                            enabled = !busy && !loading,
                            border = BorderStroke(1.dp, strokeColor),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Refresh", fontFamily = FontFamily.Default, color = textPrimaryColor)
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                }
            }
        }
    }

    // ── Dialogs ─────────────────────────────────────────────────────────────

    actionResult?.let { message ->
        AlertDialog(
            onDismissRequest = { actionResult = null },
            title = {
                Text(
                    text = "Accounts",
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = textPrimaryColor
                )
            },
            text = {
                Text(
                    text = message,
                    fontFamily = FontFamily.Default,
                    fontSize = 14.sp,
                    color = textPrimaryColor
                )
            },
            confirmButton = {
                TextButton(onClick = { actionResult = null }) {
                    Text("OK", fontFamily = FontFamily.Default, color = accentColor)
                }
            },
            containerColor = backgroundSheetColor,
            shape = RoundedCornerShape(8.dp)
        )
    }

    if (showAddUser) {
        AddUserDialog(
            isDarkTheme = isDarkTheme,
            busy = busy,
            onDismiss = { showAddUser = false },
            onConfirm = { name, password ->
                showAddUser = false
                runAction {
                    GuestAccountManager.createUser(
                        context, containerId, name, password
                    ) { line ->
                        android.util.Log.d("AccountManagementSheet", line)
                    }
                }
            }
        )
    }

    passwordTarget?.let { target ->
        ChangePasswordDialog(
            user = target,
            isDefaultUser = defaultUser != null && target == defaultUser,
            isDarkTheme = isDarkTheme,
            busy = busy,
            onDismiss = { passwordTarget = null },
            onConfirm = { password, alsoRoot ->
                passwordTarget = null
                runAction {
                    GuestAccountManager.setPassword(
                        context, containerId, target, password, alsoSetRoot = alsoRoot
                    ) { line ->
                        android.util.Log.d("AccountManagementSheet", line)
                    }
                }
            }
        )
    }

    deleteTarget?.let { target ->
        DeleteUserDialog(
            user = target.name,
            isDarkTheme = isDarkTheme,
            busy = busy,
            onDismiss = { deleteTarget = null },
            onConfirm = { removeHome ->
                deleteTarget = null
                runAction {
                    GuestAccountManager.deleteUser(
                        context, containerId, target.name, removeHome
                    ) { line ->
                        android.util.Log.d("AccountManagementSheet", line)
                    }
                }
            }
        )
    }
}

private fun rootPwLabel(state: String): String = when (state) {
    "set" -> "set"
    "empty" -> "empty (passwordless)"
    "locked" -> "locked — set one to enable su/sudo"
    else -> "no shadow database"
}

/**
 * Add-user dialog: name + optional password. Validation mirrors
 * [GuestAccountManager.isAcceptableUsername] live so errors surface early.
 */
@Composable
private fun AddUserDialog(
    isDarkTheme: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (name: String, password: String?) -> Unit
) {
    val textPrimaryColor = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondaryColor = if (isDarkTheme) TextSecondary else TextLightSecondary
    val strokeColor = if (isDarkTheme) StrokeDark else DividerLight
    val dialogBg = if (isDarkTheme) BackgroundDark else BackgroundLight
    val accent = Amber

    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    val nameError = when {
        name.isEmpty() -> null
        !GuestAccountManager.isAcceptableUsername(name) ->
            "Lowercase letters, digits, _ or -; must start with a letter; 1-32 chars"
        else -> null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Add guest user",
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.Bold,
                color = textPrimaryColor
            )
        },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.trim().lowercase() },
                    label = { Text("User name", fontFamily = FontFamily.Default) },
                    isError = nameError != null,
                    supportingText = if (nameError == null) {
                        null
                    } else {
                        {
                            Text(
                                nameError,
                                fontFamily = FontFamily.Default,
                                fontSize = 11.sp,
                                color = RedClose
                            )
                        }
                    },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Default, fontSize = 14.sp, color = textPrimaryColor),
                    shape = RoundedCornerShape(8.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = strokeColor,
                        focusedLabelColor = accent,
                        focusedTextColor = textPrimaryColor,
                        unfocusedTextColor = textPrimaryColor
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = {
                        Text("Password (optional)", fontFamily = FontFamily.Default)
                    },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Default, fontSize = 14.sp, color = textPrimaryColor),
                    shape = RoundedCornerShape(8.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = strokeColor,
                        focusedLabelColor = accent,
                        focusedTextColor = textPrimaryColor,
                        unfocusedTextColor = textPrimaryColor
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "An empty password means passwordless login (PRoot emulated " +
                        "credentials — see the mode notes above).",
                    fontFamily = FontFamily.Default,
                    fontSize = 10.sp,
                    color = textSecondaryColor,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name, password.ifBlank { null }) },
                enabled = !busy && name.isNotEmpty() && nameError == null,
                colors = ButtonDefaults.buttonColors(containerColor = accent)
            ) {
                Text("Create", fontFamily = FontFamily.Default, color = Color(0xFF14161B))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", fontFamily = FontFamily.Default, color = textSecondaryColor)
            }
        },
        containerColor = dialogBg,
        shape = RoundedCornerShape(8.dp)
    )
}

/**
 * Change-password dialog. For the default account it also offers to mirror the
 * password onto root so `su root` / the sudo shim accept one shared credential.
 */
@Composable
private fun ChangePasswordDialog(
    user: String,
    isDefaultUser: Boolean,
    isDarkTheme: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (password: String, alsoRoot: Boolean) -> Unit
) {
    val textPrimaryColor = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondaryColor = if (isDarkTheme) TextSecondary else TextLightSecondary
    val strokeColor = if (isDarkTheme) StrokeDark else DividerLight
    val dialogBg = if (isDarkTheme) BackgroundDark else BackgroundLight
    val accent = Amber

    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var alsoRoot by remember { mutableStateOf(isDefaultUser && user != "root") }

    val mismatch = password != confirm

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (user == "root") "Set root password" else "Change password: $user",
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.Bold,
                color = textPrimaryColor
            )
        },
        text = {
            Column {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("New password (empty = passwordless)", fontFamily = FontFamily.Default) },
                    singleLine = true,
                    isError = mismatch,
                    textStyle = TextStyle(fontFamily = FontFamily.Default, fontSize = 14.sp, color = textPrimaryColor),
                    shape = RoundedCornerShape(8.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = strokeColor,
                        focusedLabelColor = accent,
                        focusedTextColor = textPrimaryColor,
                        unfocusedTextColor = textPrimaryColor
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                )
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it },
                    label = { Text("Confirm password", fontFamily = FontFamily.Default) },
                    singleLine = true,
                    isError = mismatch,
                    supportingText = if (mismatch) {
                        {
                            Text(
                                "Passwords do not match",
                                fontFamily = FontFamily.Default,
                                fontSize = 11.sp,
                                color = RedClose
                            )
                        }
                    } else {
                        null
                    },
                    textStyle = TextStyle(fontFamily = FontFamily.Default, fontSize = 14.sp, color = textPrimaryColor),
                    shape = RoundedCornerShape(8.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = strokeColor,
                        focusedLabelColor = accent,
                        focusedTextColor = textPrimaryColor,
                        unfocusedTextColor = textPrimaryColor
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                if (user != "root") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                    ) {
                        Checkbox(
                            checked = alsoRoot,
                            onCheckedChange = { alsoRoot = it },
                            enabled = !busy,
                            colors = CheckboxDefaults.colors(
                                checkedColor = accent,
                                uncheckedColor = strokeColor,
                                checkmarkColor = Color(0xFF14161B)
                            )
                        )
                        Text(
                            text = "Use the same password for root (su/sudo)",
                            fontFamily = FontFamily.Default,
                            fontSize = 12.sp,
                            color = textPrimaryColor
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(password, alsoRoot && user != "root") },
                enabled = !busy && !mismatch,
                colors = ButtonDefaults.buttonColors(containerColor = accent)
            ) {
                Text("Save", fontFamily = FontFamily.Default, color = Color(0xFF14161B))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", fontFamily = FontFamily.Default, color = textSecondaryColor)
            }
        },
        containerColor = dialogBg,
        shape = RoundedCornerShape(8.dp)
    )
}

/** Delete-user confirmation; the home directory is kept unless explicitly chosen. */
@Composable
private fun DeleteUserDialog(
    user: String,
    isDarkTheme: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (removeHome: Boolean) -> Unit
) {
    val textPrimaryColor = if (isDarkTheme) TextPrimary else TextLightPrimary
    val textSecondaryColor = if (isDarkTheme) TextSecondary else TextLightSecondary
    val dialogBg = if (isDarkTheme) BackgroundDark else BackgroundLight

    var removeHome by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Delete user '$user'?",
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.Bold,
                color = textPrimaryColor
            )
        },
        text = {
            Column {
                Text(
                    text = "The account is removed from the guest (/etc/passwd, shadow, group). " +
                        "Its home directory is preserved unless you choose to delete it.",
                    fontFamily = FontFamily.Default,
                    fontSize = 13.sp,
                    color = textPrimaryColor,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Checkbox(
                        checked = removeHome,
                        onCheckedChange = { removeHome = it },
                        enabled = !busy,
                        colors = CheckboxDefaults.colors(
                            checkedColor = RedClose,
                            uncheckedColor = if (isDarkTheme) StrokeDark else DividerLight,
                            checkmarkColor = Color.White
                        )
                    )
                    Text(
                        text = "Also delete the home directory",
                        fontFamily = FontFamily.Default,
                        fontSize = 12.sp,
                        color = textPrimaryColor
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(removeHome) },
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = RedClose)
            ) {
                Text("Delete", fontFamily = FontFamily.Default, color = Color.White)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", fontFamily = FontFamily.Default, color = textSecondaryColor)
            }
        },
        containerColor = dialogBg,
        shape = RoundedCornerShape(8.dp)
    )
}
