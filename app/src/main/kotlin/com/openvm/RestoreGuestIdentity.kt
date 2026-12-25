package com.openvm

import android.content.Context
import android.util.Log
import com.openvm.bootstrap.sanitizeScriptToken
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.ArrayDeque

/** Session identity, passwd/uid, metadata, username detect. */

/**
 * K2 negative marker (sibling of [GuestAccountManager.PROVISION_MARKER]):
 * written only after 3 hard provisioning failures (passwd present, guest
 * create failed AND the host-side fallback failed). Its presence makes
 * [provisionGuestAccounts] return false immediately, so images that cannot
 * host guest accounts (e.g. Guix: no useradd/adduser/su in the immutable
 * store) stop retrying every session.
 */
private const val PROVISION_UNSUPPORTED_MARKER = "var/lib/openvm/account_provisioned_unsupported"

/**
 * K2 attempt counter (plain digits, default 0) backing the negative-marker
 * decision above. A missing /etc/passwd ("possibly still installing") is
 * never counted — only real failures are.
 */
private const val PROVISION_ATTEMPTS_FILE = "var/lib/openvm/account_provision_attempts"

/**
 * Apply session identity files for [username] on [rootfs], honoring the
 * container's privilege mode (I-02).
 *
 * Modes (all are PRoot credential EMULATION — see GuestAccountManager):
 *  - [ContainerConfig.IDENTITY_MODE_ROOT]      : legacy behavior — proot -0 fake
 *    root + passwd uid0 display alias so whoami/PS1 show the guest name.
 *  - [ContainerConfig.IDENTITY_MODE_SUDOER]    : sessions exec `su -l <user>`;
 *    the uid0 alias is REMOVED (getpwnam must resolve the real account so the
 *    su credential drop actually happens). whoami/id wrappers are not
 *    installed — the real uid answers natively.
 *  - [ContainerConfig.IDENTITY_MODE_RESTRICTED]: sessions run proot -i
 *    uid:gid; same file layout as sudoer plus no sudo shim at all.
 *
 * [identityMode] overrides the container config when the caller already
 * resolved it (TerminalController does); null = resolve from the config of the
 * container owning [rootfs] (degrading to legacy root behavior until the real
 * account is provisioned, so in-place upgrades never regress).
 */
fun ContainerRestoreEngine.applySessionIdentity(
    rootfs: File,
    username: String,
    onLog: (String) -> Unit = {},
    identityMode: String? = null
) {
    // The name can arrive from an image-baked /home directory scan
    // (detectGuestUsername) or a restored backup's config JSON. It is
    // interpolated verbatim into root-sourced /etc/profile.d scripts, the
    // Alpine /etc/profile PS1 patch, the passwd uid0 alias line and
    // /etc/openvm/username — a quote/$/colon/newline in the name would break
    // out of the generated quoting or corrupt /etc/passwd. Strip every
    // shell-/passwd-active character up front (same whitelist as the
    // launch-script generator in com.openvm.bootstrap); POSIX names and the
    // legacy "OpenVM" default pass through unchanged.
    var user = sanitizeScriptToken(username.trim(), fallback = "OpenVM")
    val config = try {
        GuestAccountManager.findContainerByRootfs(context, rootfs)
    } catch (_: Exception) {
        null
    }
    val mode = identityMode ?: GuestAccountManager.effectiveIdentityModeFor(context, config)

    if (user == "root") {
        // Still write a file so tools know intentionally-root
        try {
            File(rootfs, "etc/openvm").mkdirs()
            File(rootfs, "etc/openvm/username").writeText("root\n")
        } catch (_: Exception) {
        }
        // Remove any previous guest-as-uid0 alias so root is first again
        restorePasswdRootIdentity(rootfs)
        return
    }

    // Provision the real account (idempotent; marker file inside the rootfs).
    // Runs for every mode so the account exists even in root mode, letting
    // users switch modes later without reinstalling.
    try {
        val provisioned = provisionGuestAccounts(rootfs, onLog)
        if (provisioned) {
            val du = try {
                GuestAccountManager.findContainerByRootfs(context, rootfs)
                    ?.defaultUser?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }
            if (!du.isNullOrBlank() && mode != ContainerConfig.IDENTITY_MODE_ROOT) {
                // Same trust boundary: defaultUser comes from a config JSON that
                // may have traveled through a backup file.
                user = sanitizeScriptToken(du.trim().lowercase(), fallback = user)
            }
        }
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "provisionGuestAccounts: ${e.message}")
        onLog("! account provisioning failed: ${e.message}")
    }

    val homeGuest = "/home/$user"
    try {
        File(rootfs, "etc/openvm").mkdirs()
        File(rootfs, "etc/openvm/username").writeText("$user\n")
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "write username file: ${e.message}")
    }

    // Hostname: wizard choice (config) wins; legacy default only when unset.
    applyConfiguredHostname(rootfs, config, user)

    if (mode == ContainerConfig.IDENTITY_MODE_SUDOER ||
        mode == ContainerConfig.IDENTITY_MODE_RESTRICTED
    ) {
        // ── Real-account identity path ──────────────────────────────────
        // The passwd uid0 alias must NOT exist here: getpwnam(user) has to
        // resolve to uid>=1000 so `su -l <user>` performs the (emulated)
        // credential drop instead of silently staying root. This also strips
        // unmanaged `user:x:0:0` duplicates from older builds (I-02 req. 7).
        restorePasswdRootIdentity(rootfs, user)
        // Prefer files NSS so libnss_systemd cannot remap the real uid.
        ensureNssFilesFirst(rootfs)

        val profileD = File(rootfs, "etc/profile.d").apply { mkdirs() }
        // USER/HOME exports stay useful for GUI shells still running as
        // emulated root (desktop launched via proot -0 before its own su path).
        File(profileD, "openvm-identity.sh").writeText(buildOpenVMIdentityScript(user))
        // whoami/id wrappers are intentionally NOT installed in these modes:
        // the session user has a real (emulated) uid and identity tools must
        // answer natively — no fake-name aliases.

        // Strip legacy managed identity blocks so upgrades converge cleanly.
        stripLegacyBashrcIdentityBlocks(rootfs, user)

        // Login → bashrc chain (su -l compat) + non-login shell hooks.
        ensureLoginProfileSourcesBashrc(rootfs, user)
        ensureSystemBashrcSourcesIdentity(rootfs)

        // Ensure home exists
        try {
            File(rootfs, "home/$user").mkdirs()
        } catch (_: Exception) {
        }

        onLog("✓ Session identity: $user ($homeGuest) [mode=$mode, real account]")
        Log.i(
            ContainerRestoreEngine.TAG,
            "applySessionIdentity: user=$user mode=$mode rootfs=${rootfs.absolutePath}"
        )
        return
    }

    // ── Legacy root-mode identity path (previous behavior) ─────────────
    // Critical for GUI: getpwuid(0) / whoami / \u must not say "root"
    // while euid stays 0 so apt/dpkg still work.
    installPasswdUid0Alias(rootfs, user, homeGuest, onLog)
    // Prefer files NSS so libnss_systemd cannot map uid 0 → "root" for Qt/LXQt.
    ensureNssFilesFirst(rootfs)

    val profileD = File(rootfs, "etc/profile.d").apply { mkdirs() }
    // Normal-Linux model: system-wide only (/etc/profile.d + /etc/bash.bashrc).
    // Never rewrite ~/.bashrc — starship / oh-my-bash / user themes install and
    // persist exactly like on a regular desktop. getpwuid(0) → guest via passwd
    // alias so bash \u works without PS1 hacks. PROMPT_COMMAND is left alone so
    // theme installers own it.
    File(profileD, "openvm-identity.sh").writeText(buildOpenVMIdentityScript(user))
    // Sort last so we win over Alpine /etc/profile PS1='\h:\w\$ ' (shows localhost).
    File(profileD, "zz-openvm-prompt.sh").writeText(buildOpenVMPromptScript(user))
    // Patch Alpine stock /etc/profile so even shells that skip profile.d still get a user prompt.
    patchAlpineStockProfilePrompt(rootfs, user)

    // Non-login interactive shells (xfce4-terminal default) do not read profile.d.
    // Debian/Ubuntu ~/.bashrc sources /etc/bash.bashrc; Arch has /etc/bash.bashrc
    // when bash is installed. One-shot system hook — never touch ~/.bashrc.
    ensureSystemBashrcSourcesIdentity(rootfs)

    // whoami wrapper — real binary returns root under proot -0
    val localBin = File(rootfs, "usr/local/bin").apply { mkdirs() }
    File(localBin, "whoami").writeText(
        """
        #!/bin/sh
        if [ -n "${'$'}OPENVM_USERNAME" ] && [ "${'$'}OPENVM_USERNAME" != "root" ]; then
          echo "${'$'}OPENVM_USERNAME"
          exit 0
        fi
        if [ -r /etc/openvm/username ]; then
          u=${'$'}(tr -d '[:space:]' < /etc/openvm/username 2>/dev/null)
          if [ -n "${'$'}u" ] && [ "${'$'}u" != "root" ]; then
            echo "${'$'}u"
            exit 0
          fi
        fi
        if [ -x /usr/bin/whoami ]; then exec /usr/bin/whoami "${'$'}@"; fi
        if [ -x /bin/whoami ]; then exec /bin/whoami "${'$'}@"; fi
        echo root
        """.trimIndent() + "\n"
    )
    File(localBin, "whoami").setExecutable(true, false)

    // id -un / id -u -n → guest name; everything else → real id
    File(localBin, "id").writeText(
        """
        #!/bin/sh
        __ovm_name() {
          if [ -n "${'$'}OPENVM_USERNAME" ] && [ "${'$'}OPENVM_USERNAME" != "root" ]; then
            echo "${'$'}OPENVM_USERNAME"; return 0
          fi
          if [ -r /etc/openvm/username ]; then
            u=${'$'}(tr -d '[:space:]' < /etc/openvm/username 2>/dev/null)
            if [ -n "${'$'}u" ] && [ "${'$'}u" != "root" ]; then echo "${'$'}u"; return 0; fi
          fi
          return 1
        }
        case "${'$'}1" in
          -un|-nu)
            if __ovm_name; then exit 0; fi
            ;;
          -u)
            if [ "${'$'}2" = "-n" ] || [ "${'$'}2" = "--name" ]; then
              if __ovm_name; then exit 0; fi
            fi
            ;;
          -n)
            if [ "${'$'}2" = "-u" ]; then
              if __ovm_name; then exit 0; fi
            fi
            ;;
        esac
        if [ -x /usr/bin/id ]; then exec /usr/bin/id "${'$'}@"; fi
        if [ -x /bin/id ]; then exec /bin/id "${'$'}@"; fi
        exit 1
        """.trimIndent() + "\n"
    )
    File(localBin, "id").setExecutable(true, false)

    // Strip legacy OpenVM managed blocks from ~/.bashrc so the file is a
    // normal user bashrc again (starship/oh-my install flow identical to desktop).
    // We no longer write anything into ~/.bashrc on session start.
    stripLegacyBashrcIdentityBlocks(rootfs, user)

    // bash --login prefers ~/.bash_profile over ~/.profile (Arch). Without a
    // bashrc chain there, app Terminal never loads user themes / PATH lines.
    // Only ensures login → bashrc like stock Debian/Arch skel — does not inject themes.
    ensureLoginProfileSourcesBashrc(rootfs, user)

    // Ensure home exists
    try {
        File(rootfs, "home/$user").mkdirs()
    } catch (_: Exception) {
    }

    onLog("✓ Session identity: $user ($homeGuest) [uid0 alias + prompt]")
    Log.i(ContainerRestoreEngine.TAG, "applySessionIdentity: user=$user rootfs=${rootfs.absolutePath}")
}

/**
 * Hostname policy (I-02): the wizard's [ContainerConfig.hostname] wins when
 * set (written to /etc/hostname + /etc/hosts 127.0.1.1); otherwise keep the
 * legacy repair — a friendly "openvm" default when the image says
 * "localhost"/nothing. Idempotent; safe to call per session.
 */
internal fun ContainerRestoreEngine.applyConfiguredHostname(
    rootfs: File,
    config: ContainerConfig?,
    user: String
) {
    val configured = config?.hostname?.trim().orEmpty()
    if (configured.isNotEmpty() && GuestAccountManager.isAcceptableHostname(configured)) {
        try {
            val hn = File(rootfs, "etc/hostname")
            val current = if (hn.isFile) hn.readText().trim() else ""
            if (current != configured) {
                hn.parentFile?.mkdirs()
                hn.writeText("$configured\n")
            }
            val hosts = File(rootfs, "etc/hosts")
            if (hosts.isFile) {
                var text = hosts.readText()
                if (!text.contains(configured)) {
                    text = text.trimEnd() + "\n127.0.1.1\t$configured\n"
                    hosts.writeText(text)
                }
            }
            return
        } catch (e: Exception) {
            Log.w(ContainerRestoreEngine.TAG, "configured hostname: ${e.message}")
        }
    }
    // Legacy fallback (previous behavior): friendly default when unset.
    try {
        val hn = File(rootfs, "etc/hostname")
        val current = if (hn.isFile) hn.readText().trim() else ""
        if (current.isEmpty() || current.equals("localhost", ignoreCase = true)) {
            hn.parentFile?.mkdirs()
            hn.writeText("openvm\n")
            val hosts = File(rootfs, "etc/hosts")
            if (hosts.isFile) {
                var text = hosts.readText()
                if (!text.contains("openvm")) {
                    text = text.replace(
                        Regex("""(?m)^127\.0\.0\.1\s+localhost\b.*$"""),
                        "127.0.0.1\tlocalhost openvm"
                    )
                    if (!text.contains("openvm")) {
                        text = text.trimEnd() + "\n127.0.0.1\topenvm\n"
                    }
                    hosts.writeText(text)
                }
            }
        }
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "hostname repair: ${e.message}")
    }
}

/**
 * Provision the real guest account on [rootfs] (I-02 core).
 *
 * Idempotent via a marker file ([GuestAccountManager.PROVISION_MARKER], same
 * one-shot pattern as the other `var/lib/openvm` markers). Steps, each logged
 * with guest exit codes (GuiRootfsPrep style):
 *  1. Resolve the account name: config.defaultUser (wizard) → detected
 *     image-baked user (adopted, golden images keep their account) →
 *     config.username → "openvm".
 *  2. Create it via useradd → busybox adduser → adduser fallback chain
 *     ([GuestAccountManager.buildCreateUserScript]); supplemental groups
 *     wheel/users/audio/video when present. Images with NO user tooling
 *     at all (Guix: immutable store, no shadow suite, no su) get the
 *     account written HOST-SIDE ([provisionUserHostSide]) so it still
 *     resolves for the proot -i session identity; the password steps stay
 *     soft-fail as before.
 *  3. Password: [password] param → container pref written by the wizard
 *     ([GuestAccountManager.PREF_GUEST_PASSWORD], consumed then deleted) →
 *     empty-password policy (hash cleared: passwordless `su`, honest and
 *     functional under PRoot; rootPasswordSet=false). The SAME password is
 *     mirrored onto root so `sudo`/`su root` elevation uses one credential.
 *     chpasswd first; cryptpw/mkpasswd/openssl manual-hash fallback logged.
 *  4. Minimal ~/.bashrc (only when missing) + login→bashrc chain so
 *     `su -l <user>` behaves like a real desktop login.
 *  5. Hostname from config when set (see [applyConfiguredHostname]).
 *  6. Persist defaultUser/accountProvisioned/rootPasswordSet on the config.
 *
 * Failure policy (K2): a missing /etc/passwd is "possibly still installing"
 * and never counts. If passwd exists but BOTH the guest chain and the
 * host-side fallback fail, [PROVISION_ATTEMPTS_FILE] is incremented; at 3
 * attempts the rootfs is marked [PROVISION_UNSUPPORTED_MARKER] and
 * provisioning never retries again (sessions keep running as emulated
 * root — identity mode degrades quietly instead of looping forever).
 *
 * Returns true when a usable account exists afterwards (already provisioned
 * fast-path included). Never throws.
 */
fun ContainerRestoreEngine.provisionGuestAccounts(
    rootfs: File,
    onLog: (String) -> Unit = {},
    password: String? = null
): Boolean {
    val config = try {
        GuestAccountManager.findContainerByRootfs(context, rootfs)
    } catch (_: Exception) {
        null
    }

    // K2: this rootfs already exhausted 3 real attempts — do not retry.
    if (File(rootfs, PROVISION_UNSUPPORTED_MARKER).isFile) {
        onLog("ℹ provision: previously marked unsupported")
        // The image can never host accounts — drop any pending install-time
        // password instead of keeping plaintext in prefs forever.
        config?.let { deletePendingPasswordPref(it) }
        return false
    }
    val marker = File(rootfs, GuestAccountManager.PROVISION_MARKER)

    if (marker.isFile) {
        // Fast path: make sure config flags match the provisioned rootfs
        // (older backups can carry a pre-provisioning config JSON).
        val cfg = config ?: return true
        if (!cfg.accountProvisioned || cfg.defaultUser.isNullOrBlank()) {
            val detected = detectGuestUsername(rootfs)
            val du = cfg.defaultUser?.takeIf { it.isNotBlank() } ?: detected ?: cfg.username
            if (!du.isNullOrBlank() && du != "root") {
                try {
                    val manager = ContainerManager(context)
                    manager.getContainer(cfg.id)?.let {
                        manager.updateContainer(it.copy(defaultUser = du, accountProvisioned = true))
                    }
                } catch (e: Exception) {
                    Log.w(ContainerRestoreEngine.TAG, "provision flag sync: ${e.message}")
                }
            }
        }
        // Pre-provisioned image (golden image / clone / restored backup):
        // a password the user set at install time still has to reach the
        // account — apply + delete it instead of leaking it silently.
        val cfgNow = (ContainerManager(context).getContainer(cfg.id)) ?: cfg
        applyPendingPasswordOnProvisionedRootfs(rootfs, cfgNow, onLog)
        return true
    }

    if (!File(rootfs, "etc/passwd").isFile) {
        // Legacy/sparse rootfs without a user database (old NixOS-minimal
        // images even ship a dangling /etc/passwd symlink) — not a hard
        // error; possibly still installing. Not counted as a failed attempt.
        return false
    }

    // 1) Resolve account name.
    val detected = detectGuestUsername(rootfs)
    // An explicit defaultUser means the user picked a name at install time
    // (or post-install account management) — that choice must win over
    // whatever account the image happened to bake in.
    val explicitDefault = config?.defaultUser?.trim()?.takeIf { it.isNotEmpty() }
    val desired = explicitDefault
        ?: detected
        ?: config?.username?.takeIf { it.isNotBlank() && it != "root" }
        ?: GuestAccountManager.DEFAULT_GUEST_USER
    var user = desired.trim().lowercase()
    if (!GuestAccountManager.isAcceptableUsername(user)) {
        onLog("! provision: invalid user name '$user' — falling back to '${GuestAccountManager.DEFAULT_GUEST_USER}'")
        user = GuestAccountManager.DEFAULT_GUEST_USER
    }
    // Golden images that already bake a real account keep it (adoption):
    // detection is ground truth over a wizard name that was never created —
    // EXCEPT when the name was an explicit user choice (defaultUser above).
    if (explicitDefault == null && detected != null && detected != user) {
        val detectedLc = detected.trim().lowercase()
        if (GuestAccountManager.isAcceptableUsername(detectedLc)) {
            onLog("ℹ provision: adopting image user '$detectedLc' (requested '$user')")
            user = detectedLc
        }
    }

    val shell = GuestAccountManager.resolveShell(rootfs, config?.defaultShell)

    // 2) Create the account (idempotent per-user). Distros with no user
    //    management tools at all (Guix: no useradd/adduser/su in the
    //    immutable store) fall back to a host-side passwd/group write so
    //    the account still resolves for identity (proot -i uid:gid).
    val rcCreate = GuestAccountManager.runGuestRoot(
        context, rootfs,
        GuestAccountManager.buildCreateUserScript(user, shell)
    ) { line ->
        if (line.startsWith("!") || line.startsWith("OK_") || line.contains("exit=")) {
            onLog("provision: $line")
        }
    }
    if (rcCreate != 0) {
        onLog("! provision: user creation failed for '$user' (exit $rcCreate)")
        onLog("ℹ provision: falling back to host-side account creation (image has no useradd)")
        if (!provisionUserHostSide(rootfs, user, shell, onLog)) {
            val gaveUp = recordFailedProvisionAttempt(rootfs, onLog)
            if (gaveUp) config?.let { deletePendingPasswordPref(it) }
            return false
        }
        // Host-side account exists — continue with the password/home/marker
        // steps below exactly like a guest-side success (password steps may
        // still soft-fail on images without chpasswd/shadow; that is fine).
    }

    // 3) Passwords (user + root mirror).
    var pw = password
    var pwFromPref = false
    if (pw.isNullOrEmpty() && config != null) {
        try {
            val prefsName = "container_${config.id}_settings"
            val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            val fromPrefs = prefs.getString(GuestAccountManager.PREF_GUEST_PASSWORD, null)
            if (!fromPrefs.isNullOrEmpty()) {
                pw = fromPrefs
                pwFromPref = true
            }
        } catch (e: Exception) {
            Log.w(ContainerRestoreEngine.TAG, "provision password pref: ${e.message}")
        }
    }
    val effectivePw = if (pw != null && GuestAccountManager.isAcceptablePassword(pw)) pw else ""
    if (pw != null && !GuestAccountManager.isAcceptablePassword(pw)) {
        onLog("⚠ provision: rejected unusable password — using passwordless policy")
    }
    val rcUserPw = GuestAccountManager.runGuestRoot(
        context, rootfs,
        GuestAccountManager.buildSetPasswordScript(user, effectivePw)
    ) { line -> if (line.startsWith("!") || line.startsWith("OK_") || line.contains("exit=")) onLog("provision: $line") }
    val rcRootPw = GuestAccountManager.runGuestRoot(
        context, rootfs,
        GuestAccountManager.buildSetPasswordScript("root", effectivePw)
    ) { line -> if (line.startsWith("!") || line.startsWith("OK_") || line.contains("exit=")) onLog("provision: $line") }
    val rootPasswordSet = effectivePw.isNotEmpty() && rcUserPw == 0 && rcRootPw == 0
    if (effectivePw.isEmpty()) {
        onLog("ℹ provision: no password provided — user and root set passwordless (PRoot emulated credentials)")
    }

    // 4) Home + minimal dotfiles (never overwrite user files) + login chain.
    ensureProvisionedHome(rootfs, user)
    try {
        ensureLoginProfileSourcesBashrc(rootfs, user)
        ensureSystemBashrcSourcesIdentity(rootfs)
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "provision login chain: ${e.message}")
    }

    // 5) Hostname (config wins, applied host-side; idempotent).
    config?.hostname?.takeIf { it.isNotBlank() }?.let { hn ->
        if (GuestAccountManager.isAcceptableHostname(hn)) {
            val rc = GuestAccountManager.runGuestRoot(
                context, rootfs,
                GuestAccountManager.buildSetHostnameScript(hn)
            ) { line -> if (line.startsWith("!") || line.startsWith("OK_")) onLog("provision: $line") }
            if (rc != 0) onLog("⚠ provision: hostname step failed (exit $rc)")
        } else {
            onLog("⚠ provision: invalid hostname '$hn' ignored")
        }
    }

    // 6) Persist config + marker.
    try {
        val manager = ContainerManager(context)
        manager.getContainer(config?.id ?: "")?.let { current ->
            manager.updateContainer(
                current.copy(
                    username = user,
                    defaultUser = user,
                    accountProvisioned = true,
                    rootPasswordSet = rootPasswordSet
                )
            )
        }
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "provision config persist: ${e.message}")
    }
    if (pwFromPref && config != null) {
        // Delete the pending password only once it is actually applied (or is
        // unusable). A soft-failed password step (image without chpasswd/
        // cryptpw/shadow tooling) keeps the pref so the next provisioning
        // pass — every session start — retries instead of silently dropping
        // the user's choice.
        if (effectivePw.isEmpty() || (rcUserPw == 0 && rcRootPw == 0)) {
            deletePendingPasswordPref(config)
        } else {
            onLog("⚠ provision: password step failed (exit $rcUserPw/$rcRootPw) — kept for retry on next session")
        }
    }
    try {
        marker.parentFile?.mkdirs()
        marker.writeText("user=$user shell=$shell rootPasswordSet=$rootPasswordSet\n")
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "provision marker: ${e.message}")
    }

    onLog("✓ Guest account provisioned: '$user' (uid>=1000, shell $shell)")
    return true
}

/**
 * Host-side account fallback (K2) for images whose guest has no usable
 * useradd/adduser (Guix ships neither — the store is immutable and there is
 * no shadow suite).
 *
 * HONEST scope: this only makes the account RESOLVE — getpwnam lookups and
 * the proot -i uid:gid session identity — plus a home directory created
 * through app-side file writes. It cannot give the guest su/sudo or a
 * password database those images simply do not have; the password steps of
 * [provisionGuestAccounts] intentionally stay soft-fail.
 *
 * Idempotent: an existing "user:" line in /etc/passwd counts as success.
 * Returns true only when the passwd line verifiably persisted (read back).
 */
private fun provisionUserHostSide(
    rootfs: File,
    user: String,
    shell: String,
    onLog: (String) -> Unit
): Boolean {
    val passwd = File(rootfs, "etc/passwd")
    if (!passwd.isFile) {
        onLog("! provision: host-side fallback needs a regular /etc/passwd")
        return false
    }
    return try {
        val raw = passwd.readText()
        val lines = raw.lines()
        // grep -q "^user:" equivalent, reading the file instead of exec'ing.
        if (lines.any { it.startsWith("$user:") }) {
            onLog("provision: host-side — '$user' already present in /etc/passwd (idempotent)")
            return true
        }
        // Smallest free uid >= 1000 (same policy as the guest-side script);
        // GID mirrors the UID so `proot -i uid:gid` stays symmetric.
        val usedUids = mutableSetOf<Int>()
        for (line in lines) {
            if (line.isBlank() || line.startsWith("#")) continue
            val parts = line.split(':')
            if (parts.size >= 3) {
                parts[2].toIntOrNull()?.let { usedUids.add(it) }
            }
        }
        var uid = 1000
        while (uid in usedUids) uid++
        val gid = uid
        val sh = shell.trim().ifBlank { "/bin/sh" }
        onLog("provision: host-side passwd append — $user:x:$uid:$gid:OpenVM user:/home/$user:$sh")
        // Start on a fresh line even when a malformed passwd lacks its final
        // newline — a plain append would otherwise corrupt the last entry.
        val prefix = if (raw.isNotEmpty() && !raw.endsWith("\n")) "\n" else ""
        passwd.appendText(prefix + "$user:x:$uid:$gid:OpenVM user:/home/$user:$sh\n")

        // Group entry — best effort; not every image ships a regular
        // /etc/group, and a group failure must not fail the whole fallback.
        try {
            val group = File(rootfs, "etc/group")
            if (group.isFile) {
                val groupRaw = group.readText()
                if (groupRaw.lines().any { it.startsWith("$user:") }) {
                    onLog("provision: host-side — '$user' already present in /etc/group")
                } else {
                    val groupPrefix = if (groupRaw.isNotEmpty() && !groupRaw.endsWith("\n")) "\n" else ""
                    group.appendText(groupPrefix + "$user:x:$gid:\n")
                    onLog("provision: host-side group append — $user:x:$gid:")
                }
            } else {
                onLog("⚠ provision: host-side group skipped — /etc/group is not a regular file")
            }
        } catch (e: Exception) {
            onLog("⚠ provision: host-side group step failed (${e.message}) — continuing")
        }

        // Home directory + success sentinel; permission bits are owner-only
        // (single-argument setters). Failures are logged but never abort —
        // success below is defined purely by the passwd line persisting.
        try {
            val home = File(rootfs, "home/$user")
            if (!home.isDirectory) home.mkdirs()
            val sentinel = File(home, ".openvm-home-ok")
            if (!sentinel.isFile) sentinel.writeText("openvm host-side provision ok\n")
            if (!home.setWritable(true) || !home.setReadable(true) || !home.setExecutable(true)) {
                onLog("⚠ provision: host-side home permissions could not be fully applied (continuing)")
            }
        } catch (e: Exception) {
            onLog("⚠ provision: host-side home step failed (${e.message}) — continuing")
        }

        // Success is defined by the passwd line actually being on disk.
        val persisted = passwd.readLines().any { it.startsWith("$user:") }
        if (!persisted) {
            onLog("! provision: host-side passwd append did not persist")
        }
        persisted
    } catch (e: Exception) {
        onLog("! provision: host-side fallback failed: ${e.message}")
        Log.w(ContainerRestoreEngine.TAG, "provisionUserHostSide: ${e.message}")
        false
    }
}

/**
 * Count one HARD provisioning failure (passwd present, guest create failed AND
 * [provisionUserHostSide] failed). A missing /etc/passwd ("still installing")
 * is never counted. At 3 attempts the rootfs is marked
 * [PROVISION_UNSUPPORTED_MARKER] so provisioning stops retrying every session.
 *
 * @return true when the unsupported marker was just written (gave up).
 */
private fun recordFailedProvisionAttempt(rootfs: File, onLog: (String) -> Unit): Boolean {
    try {
        val attemptsFile = File(rootfs, PROVISION_ATTEMPTS_FILE)
        val previous = if (attemptsFile.isFile) {
            attemptsFile.readText().trim().toIntOrNull() ?: 0
        } else {
            0
        }
        val attempts = previous + 1
        attemptsFile.parentFile?.mkdirs()
        attemptsFile.writeText(attempts.toString())
        if (attempts >= 3) {
            val unsupported = File(rootfs, PROVISION_UNSUPPORTED_MARKER)
            unsupported.parentFile?.mkdirs()
            unsupported.writeText("attempts=$attempts\n")
            onLog("! provision: giving up after 3 failed attempts — this image cannot host guest accounts; sessions run as root")
            return true
        } else {
            onLog("⚠ provision: attempt $attempts of 3 failed — retrying next session")
        }
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "recordFailedProvisionAttempt: ${e.message}")
    }
    return false
}

/**
 * Remove a pending install-time password from device storage (used once it is
 * applied, or when the image can never consume it).
 */
internal fun ContainerRestoreEngine.deletePendingPasswordPref(config: ContainerConfig) {
    try {
        context.getSharedPreferences("container_${config.id}_settings", Context.MODE_PRIVATE)
            .edit().remove(GuestAccountManager.PREF_GUEST_PASSWORD).apply()
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "deletePendingPasswordPref: ${e.message}")
    }
}

/**
 * Fast-path password application for rootfs images that already carry the
 * provisioning marker (golden images, clones, restored backups): a password
 * captured at install time still has to reach the account and the mirrored
 * root credential — otherwise it silently sits in device storage forever.
 * The pref is deleted on success and kept for retry otherwise.
 */
private fun ContainerRestoreEngine.applyPendingPasswordOnProvisionedRootfs(
    rootfs: File,
    config: ContainerConfig,
    onLog: (String) -> Unit
) {
    val prefs = try {
        context.getSharedPreferences("container_${config.id}_settings", Context.MODE_PRIVATE)
    } catch (_: Exception) {
        return
    }
    val pending = try {
        prefs.getString(GuestAccountManager.PREF_GUEST_PASSWORD, null)
    } catch (_: Exception) {
        null
    }
    if (pending == null) return
    if (!GuestAccountManager.isAcceptablePassword(pending)) {
        // Unusable value — drop it instead of keeping plaintext forever.
        deletePendingPasswordPref(config)
        return
    }
    val user = config.defaultUser?.trim()?.takeIf { it.isNotEmpty() && it != "root" }
        ?: detectGuestUsername(rootfs)
        ?: config.username?.takeIf { it.isNotBlank() && it != "root" }
    val rcUser = if (user != null) {
        GuestAccountManager.runGuestRoot(
            context, rootfs,
            GuestAccountManager.buildSetPasswordScript(user, pending)
        ) { line -> if (line.startsWith("!") || line.startsWith("OK_") || line.contains("exit=")) onLog("provision: $line") }
    } else {
        0
    }
    val rcRoot = GuestAccountManager.runGuestRoot(
        context, rootfs,
        GuestAccountManager.buildSetPasswordScript("root", pending)
    ) { line -> if (line.startsWith("!") || line.startsWith("OK_") || line.contains("exit=")) onLog("provision: $line") }
    if (rcUser == 0 && rcRoot == 0) {
        deletePendingPasswordPref(config)
        try {
            val manager = ContainerManager(context)
            manager.getContainer(config.id)?.let {
                manager.updateContainer(it.copy(rootPasswordSet = true))
            }
        } catch (e: Exception) {
            Log.w(ContainerRestoreEngine.TAG, "provision fast-path flag sync: ${e.message}")
        }
        onLog("✓ provision: install-time password applied to pre-provisioned image")
    } else {
        onLog("⚠ provision: install-time password not applied yet (exit $rcUser/$rcRoot) — kept for retry")
    }
}

/**
 * Ensure the provisioned account has a home directory with a minimal, standard
 * ~/.bashrc — written ONLY when missing so golden-image/user files are never
 * clobbered (same policy as the rest of the identity stack).
 */
internal fun ContainerRestoreEngine.ensureProvisionedHome(rootfs: File, user: String) {
    try {
        val home = File(rootfs, "home/$user")
        if (!home.isDirectory) home.mkdirs()
        val bashrc = File(home, ".bashrc")
        if (!bashrc.isFile) {
            bashrc.writeText(
                """
                # ~/.bashrc — OpenVM default (edit freely; OpenVM will not rewrite it)
                case ${'$'}- in *i*) ;; *) return ;; esac
                [ -f ~/.bash_aliases ] && . ~/.bash_aliases
                """.trimIndent() + "\n"
            )
        }
        val profile = File(home, ".profile")
        if (!profile.isFile) {
            profile.writeText(
                """
                # ~/.profile — OpenVM default
                if [ -n "${'$'}BASH_VERSION" ] && [ -f "${'$'}HOME/.bashrc" ]; then
                  . "${'$'}HOME/.bashrc"
                fi
                """.trimIndent() + "\n"
            )
        }
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "ensureProvisionedHome: ${e.message}")
    }
}

/**
 * Session identity exports for /etc/profile.d (USER/HOME/OPENVM_USERNAME).
 * Prompt is handled separately by [buildOpenVMPromptScript] (zz-*.sh).
 */
internal fun buildOpenVMIdentityScript(username: String): String {
    val user = username.trim().ifBlank { "OpenVM" }
    return """
        # OpenVM session identity (system-wide — do not put this in ~/.bashrc)
        # proot -0 keeps real uid 0 for sudo/apt; passwd uid0 alias makes \u/whoami
        # show the guest name. This file only sets USER/HOME for the shell env.
        if [ -z "${'$'}OPENVM_USERNAME" ] || [ "${'$'}OPENVM_USERNAME" = "root" ]; then
          if [ -r /etc/openvm/username ]; then
            __ovm_u=${'$'}(tr -d '[:space:]' < /etc/openvm/username 2>/dev/null)
            if [ -n "${'$'}__ovm_u" ] && [ "${'$'}__ovm_u" != "root" ]; then
              OPENVM_USERNAME="${'$'}__ovm_u"
            fi
            unset __ovm_u
          fi
        fi
        if [ -z "${'$'}OPENVM_USERNAME" ] || [ "${'$'}OPENVM_USERNAME" = "root" ]; then
          OPENVM_USERNAME="$user"
        fi
        export OPENVM_USERNAME
        if [ -n "${'$'}OPENVM_USERNAME" ] && [ "${'$'}OPENVM_USERNAME" != "root" ]; then
          export USER="${'$'}OPENVM_USERNAME"
          export LOGNAME="${'$'}OPENVM_USERNAME"
          export HOME="/home/${'$'}OPENVM_USERNAME"
          if [ -d "${'$'}HOME" ] && { [ "${'$'}PWD" = "/root" ] || [ "${'$'}PWD" = "/" ]; }; then
            cd "${'$'}HOME" 2>/dev/null || true
          fi
        fi
        """.trimIndent() + "\n"
}

/**
 * Force guest username into PS1. Alpine stock prompt is hostname-only
 * (`\h:\w\$ ` → `localhost:~#`). Under proot, bash `\h` often stays localhost
 * even when /etc/hostname is rewritten — so never rely on `\h` for identity.
 *
 * Filename should sort last (zz-*) so it runs after Alpine /etc/profile.d peers.
 */
internal fun buildOpenVMPromptScript(username: String): String {
    val user = username.trim().ifBlank { "OpenVM" }
    return """
        # OpenVM prompt (zz — last profile.d): guest user, not hostname-only
        # Skip when starship / user themes own the prompt.
        if [ -z "${'$'}{STARSHIP_SHELL:-}" ] && [ -z "${'$'}{OPENVM_KEEP_PS1:-}" ]; then
          __ovm_u="${'$'}{OPENVM_USERNAME:-}"
          if [ -z "${'$'}__ovm_u" ] || [ "${'$'}__ovm_u" = "root" ]; then
            if [ -r /etc/openvm/username ]; then
              __ovm_u=${'$'}(tr -d '[:space:]' < /etc/openvm/username 2>/dev/null)
            fi
          fi
          if [ -z "${'$'}__ovm_u" ] || [ "${'$'}__ovm_u" = "root" ]; then
            __ovm_u="${'$'}{USER:-}"
          fi
          if [ -z "${'$'}__ovm_u" ] || [ "${'$'}__ovm_u" = "root" ]; then
            __ovm_u="$user"
          fi
          export USER="${'$'}__ovm_u"
          export LOGNAME="${'$'}__ovm_u"
          # Always put guest username first. Avoid \h (proot gethostname → localhost).
          PS1="${'$'}__ovm_u:\\w\\${'$'} "
          export PS1
          unset __ovm_u
        fi
        """.trimIndent() + "\n"
}

/**
 * Replace Alpine's hostname-only PS1 in /etc/profile with a username prompt.
 * Returns true if the file was modified.
 */
internal fun patchAlpineStockProfilePrompt(rootfs: File, username: String): Boolean {
    val user = username.trim().ifBlank { "OpenVM" }
    val isAlpine = File(rootfs, "etc/alpine-release").isFile ||
        runCatching {
            File(rootfs, "etc/os-release").takeIf { it.isFile }?.readText()
                ?.contains("alpine", ignoreCase = true) == true
        }.getOrDefault(false)
    if (!isAlpine) return false
    val profile = File(rootfs, "etc/profile")
    if (!profile.isFile) return false
    return try {
        val raw = profile.readText()
        // Stock Alpine: PS1='\h:\w\$ '  (and zsh %m hostname form)
        var next = raw
            .replace("PS1='\\h:\\w\\$ '", "PS1=\"$user:\\w\\$ \"")
            .replace("PS1=\"\\h:\\w\\$ \"", "PS1=\"$user:\\w\\$ \"")
            .replace("PS1='%m:%~%# '", "PS1='$user:%~%# '")
            .replace("PS1=\"%m:%~%# \"", "PS1=\"$user:%~%# \"")
        // Fallback branch uses ${HOSTNAME%%.*} which is also localhost under proot
        if (next.contains("PS1='\${HOSTNAME%%.*}:\$PWD'") ||
            next.contains("PS1=\"\${HOSTNAME%%.*}:\$PWD\"")
        ) {
            next = next
                .replace("PS1='\${HOSTNAME%%.*}:\$PWD'", "PS1=\"$user:\$PWD\"")
                .replace("PS1=\"\${HOSTNAME%%.*}:\$PWD\"", "PS1=\"$user:\$PWD\"")
        }
        // Broader: any remaining PS1 that is only \h:…
        if (next.contains("PS1='\\h:")) {
            next = next.replace(Regex("""PS1='\\h:[^']*'"""), "PS1=\"$user:\\w\\$ \"")
        }
        if (next != raw) {
            profile.writeText(next)
            Log.i(ContainerRestoreEngine.TAG, "patchAlpineStockProfilePrompt: PS1 → $user")
            true
        } else {
            false
        }
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "patchAlpineStockProfilePrompt: ${e.message}")
        false
    }
}

/**
 * Guest PATH bootstrap for login shells.
 *
 * Why: Terminal mode uses `bash --login` with a clean system PATH. Tools like
 * OpenCode install to `$HOME/.opencode/bin` and only append to `~/.bashrc`.
 * Desktop GUI terminals source bashrc (non-login) so they "just work"; app
 * Terminal would report `command not found` without user-local bins here.
 *
 * Also hooks PROMPT_COMMAND so dirs created mid-session (curl|bash installers)
 * appear on PATH after the next prompt without `source ~/.bashrc`.
 */
internal fun ContainerRestoreEngine.buildUserPathProfileScript(): String {
    // $ must be escaped as ${'$'} inside Kotlin raw/trimIndent for guest shell.
    // Login shells only (profile.d). No PROMPT_COMMAND — mid-session installs
    // need `source ~/.bashrc` or a new tab, same as a normal Linux desktop.
    return """
        # OpenVM PATH (system-wide profile.d — not written into ~/.bashrc)
        # Clean base PATH once (no Android host leakage), then common user tool bins.
        __ovm_base_path=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
        if [ -z "${'$'}{__OVM_PATH_BASE_SET:-}" ]; then
          PATH="${'$'}__ovm_base_path"
          export __OVM_PATH_BASE_SET=1
        fi
        __ovm_prepend_path() {
          __ovm_d="${'$'}1"
          [ -n "${'$'}__ovm_d" ] && [ -d "${'$'}__ovm_d" ] || return 0
          case ":${'$'}{PATH}:" in
            *":${'$'}{__ovm_d}:"*) ;;
            *) PATH="${'$'}__ovm_d:${'$'}PATH" ;;
          esac
        }
        if [ -n "${'$'}HOME" ]; then
          __ovm_prepend_path "${'$'}HOME/.local/bin"
          __ovm_prepend_path "${'$'}HOME/bin"
          __ovm_prepend_path "${'$'}HOME/.opencode/bin"
          __ovm_prepend_path "${'$'}HOME/.cargo/bin"
          __ovm_prepend_path "${'$'}HOME/.npm-global/bin"
          __ovm_prepend_path "${'$'}HOME/.npm/bin"
          __ovm_prepend_path "${'$'}HOME/go/bin"
          __ovm_prepend_path "${'$'}HOME/.bun/bin"
          __ovm_prepend_path "${'$'}HOME/.deno/bin"
          __ovm_prepend_path "${'$'}HOME/.local/share/fnm"
        fi
        export PATH
        unset __ovm_base_path
        """.trimIndent() + "\n"
}

/**
 * System bashrc hook so non-login GUI terminals get USER/HOME without editing
 * the user's ~/.bashrc (normal Linux: user file is entirely theirs).
 */
internal fun ContainerRestoreEngine.ensureSystemBashrcSourcesIdentity(rootfs: File) {
    val marker = "# OpenVM: system identity (managed — not for ~/.bashrc)"
    val snippet = """
        $marker
        if [ -r /etc/profile.d/openvm-path.sh ]; then
          . /etc/profile.d/openvm-path.sh
        fi
        if [ -r /etc/profile.d/openvm-identity.sh ]; then
          . /etc/profile.d/openvm-identity.sh
        fi
        if [ -r /etc/profile.d/zz-openvm-prompt.sh ]; then
          . /etc/profile.d/zz-openvm-prompt.sh
        fi
        """.trimIndent()

    val candidates = listOf(
        File(rootfs, "etc/bash.bashrc"),
        File(rootfs, "etc/bashrc")
    )
    // Prefer the file that exists; if neither, create Debian-style bash.bashrc
    val target = candidates.firstOrNull { it.isFile } ?: File(rootfs, "etc/bash.bashrc")
    try {
        if (!com.openvm.util.GuestShellFiles.ensureParentDir(target)) return
        val existing = com.openvm.util.GuestShellFiles.readTextOrEmpty(target)
        if (existing.contains(marker) || existing.contains("openvm-identity.sh")) {
            // Refresh managed system block only (not user home files)
            if (existing.contains(marker)) {
                val next = com.openvm.util.GuestShellFiles.upsertManagedBlock(
                    existing = existing,
                    startMarker = marker,
                    endMarker = "# OpenVM: system identity end",
                    blockBody = snippet + "\n# OpenVM: system identity end\n",
                    prependIfMissing = false
                )
                if (next != existing) {
                    com.openvm.util.GuestShellFiles.writeTextSafe(target, next)
                }
            }
            return
        }
        val body = if (existing.isBlank()) {
            snippet + "\n# OpenVM: system identity end\n"
        } else {
            existing.trimEnd() + "\n\n" + snippet + "\n# OpenVM: system identity end\n"
        }
        com.openvm.util.GuestShellFiles.writeTextSafe(target, body)
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "system bashrc identity: ${e.message}")
    }
}

/** Remove old per-user managed identity footers/headers from ~/.bashrc files. */
internal fun ContainerRestoreEngine.stripLegacyBashrcIdentityBlocks(rootfs: File, user: String) {
    val startMarkers = listOf(
        "# OpenVM identity (managed — do not remove)",
        "# OpenVM identity (managed"
    )
    val endMarker = "# OpenVM identity end"
    val bashrcs = mutableListOf<File>()
    File(rootfs, "home").listFiles()?.filter { it.isDirectory }?.forEach { home ->
        bashrcs.add(File(home, ".bashrc"))
    }
    bashrcs.add(File(rootfs, "root/.bashrc"))
    bashrcs.add(File(rootfs, "home/$user/.bashrc"))
    bashrcs.distinctBy { it.absolutePath }.forEach { brc ->
        try {
            if (!brc.isFile) return@forEach
            var text = com.openvm.util.GuestShellFiles.readTextOrEmpty(brc)
            var changed = false
            for (sm in startMarkers) {
                if (text.contains(sm)) {
                    val next = com.openvm.util.GuestShellFiles.stripManagedBlock(text, sm, endMarker)
                    if (next != text) {
                        text = next
                        changed = true
                    }
                }
            }
            // Also drop one-off "export USER=" lines install scripts appended (identity is system-wide now)
            // Do NOT strip user-authored exports — only exact installer fingerprints if present.
            if (changed) {
                com.openvm.util.GuestShellFiles.writeTextSafe(brc, text)
                Log.i(ContainerRestoreEngine.TAG, "stripped legacy identity block from ${brc.absolutePath}")
            }
        } catch (e: Exception) {
            Log.w(ContainerRestoreEngine.TAG, "strip bashrc ${brc.absolutePath}: ${e.message}")
        }
    }
}

/**
 * Ensure bash login shells source `~/.bashrc` (where users install themes).
 *
 * Bash --login reads the **first** of: `~/.bash_profile`, `~/.bash_login`, `~/.profile`.
 * Arch typically uses `.bash_profile`; Debian/Ubuntu often only `.profile`.
 * Older OpenVM only patched `.profile`, so Arch login terminals never loaded
 * bashrc themes after restart.
 */
internal fun ContainerRestoreEngine.ensureLoginProfileSourcesBashrc(rootfs: File, user: String) {
    val startMarker = "# OpenVM: source bashrc for login shells (managed)"
    val endMarker = "# OpenVM: source bashrc end"
    val snippet = """
        $startMarker
        if [ -n "${'$'}BASH_VERSION" ]; then
          if [ -f "${'$'}HOME/.bashrc" ]; then
            . "${'$'}HOME/.bashrc"
          fi
        fi
        $endMarker
        """.trimIndent()

    val homes = mutableListOf<File>()
    File(rootfs, "home").listFiles()?.filter { it.isDirectory }?.forEach { homes.add(it) }
    homes.add(File(rootfs, "root"))
    homes.add(File(rootfs, "home/$user"))

    homes.distinctBy { it.absolutePath }.forEach { home ->
        // Always ensure .bash_profile exists when missing — bash prefers it over
        // .profile, so a patched .profile alone is ignored on Arch/login shells.
        val ensured = linkedSetOf<File>()
        ensured.add(File(home, ".bash_profile"))
        if (File(home, ".profile").isFile) ensured.add(File(home, ".profile"))
        if (File(home, ".bash_login").isFile) ensured.add(File(home, ".bash_login"))

        ensured.forEach { profile ->
            try {
                if (!com.openvm.util.GuestShellFiles.ensureParentDir(profile)) {
                    Log.w(ContainerRestoreEngine.TAG, "profile patch skipped (no parent): ${profile.absolutePath}")
                    return@forEach
                }
                val existing = com.openvm.util.GuestShellFiles.readTextOrEmpty(profile)
                // Already chains bashrc without our marker (Arch skel / Debian) — leave alone.
                if (!existing.contains(startMarker) && existing.contains("bashrc")) {
                    return@forEach
                }
                val next = com.openvm.util.GuestShellFiles.upsertManagedBlock(
                    existing = existing,
                    startMarker = startMarker,
                    endMarker = endMarker,
                    blockBody = snippet,
                    prependIfMissing = false
                )
                if (next != existing &&
                    !com.openvm.util.GuestShellFiles.writeTextSafe(profile, next)
                ) {
                    Log.w(ContainerRestoreEngine.TAG, "profile patch write failed: ${profile.absolutePath}")
                }
            } catch (e: Exception) {
                Log.w(ContainerRestoreEngine.TAG, "profile patch ${profile.absolutePath}: ${e.message}")
            }
        }
    }
}

/**
 * Insert (or refresh) a passwd line so getpwuid(0) returns [user], not "root".
 *
 * glibc returns the **first** passwd entry matching the uid. Under proot -0,
 * euid is always 0, so without this XFCE/bash always show "root". Keeping a
 * real `root:x:0:0:…` line afterward preserves getpwnam("root"). The original
 * user:x:1000 entry is left for filesystem ownership consistency.
 *
 * Marker comment lets us re-apply cleanly on every GUI/terminal start.
 */
internal fun ContainerRestoreEngine.installPasswdUid0Alias(
    rootfs: File,
    user: String,
    homeGuest: String,
    onLog: (String) -> Unit = {}
) {
    val passwd = File(rootfs, "etc/passwd")
    if (!passwd.isFile) {
        onLog("⚠ /etc/passwd missing — cannot install uid0 identity alias")
        return
    }
    try {
        val marker = "# openvm-uid0-alias"
        val aliasLine = "$user:x:0:0:$user:$homeGuest:/bin/bash"
        val raw = passwd.readText()
        // Drop previous managed alias block(s)
        val lines = raw.lines().toMutableList()
        val cleaned = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.trim() == marker || line.trim().startsWith("$marker ")) {
                // Skip marker + following alias line if it is a uid-0 alias for a user
                i++
                if (i < lines.size) {
                    val next = lines[i]
                    val parts = next.split(':')
                    if (parts.size >= 3 && parts[2] == "0" && parts[0] != "root") {
                        i++ // skip old alias
                        continue
                    }
                }
                continue
            }
            // Also strip any prior unmanaged "user:x:0:0:…" that is not root
            // only if name matches our session user (avoid deleting system accounts)
            val parts = line.split(':')
            if (parts.size >= 3 && parts[0] == user && parts[2] == "0") {
                i++
                continue
            }
            cleaned.add(line)
            i++
        }
        // Ensure a real root line exists
        val hasRoot = cleaned.any {
            val p = it.split(':')
            p.size >= 3 && p[0] == "root" && p[2] == "0"
        }
        if (!hasRoot) {
            cleaned.add(0, "root:x:0:0:root:/root:/bin/bash")
        }
        // Prepend alias so getpwuid(0) hits the guest name first
        val body = (listOf(marker, aliasLine) + cleaned)
            .joinToString("\n")
            .trimEnd() + "\n"
        passwd.writeText(body)

        // Optional: nss uses gshadow/group; map group 0 display name is usually fine as root.
        // Ensure shell is valid.
        onLog("✓ passwd uid0 alias: getpwuid(0) → $user (apt still root-capable)")
        Log.i(ContainerRestoreEngine.TAG, "installPasswdUid0Alias: $user → uid 0 first match")
    } catch (e: Exception) {
        Log.e(ContainerRestoreEngine.TAG, "installPasswdUid0Alias failed", e)
        onLog("! passwd identity alias failed: ${e.message}")
    }
}

/**
 * Force `passwd`/`group` to resolve via files first (or only).
 * On Debian, `passwd: files systemd` can make getpwuid(0) return root for
 * Qt/LXQt even when a uid0 alias exists earlier in /etc/passwd.
 */
internal fun ContainerRestoreEngine.ensureNssFilesFirst(rootfs: File) {
    val nss = File(rootfs, "etc/nsswitch.conf")
    if (!nss.isFile) return
    try {
        val text = nss.readText()
        val updated = text.lines().joinToString("\n") { line ->
            when {
                line.matches(Regex("""^passwd:\s*.*""")) -> "passwd:         files"
                line.matches(Regex("""^group:\s*.*""")) -> "group:          files"
                line.matches(Regex("""^shadow:\s*.*""")) -> "shadow:         files"
                line.matches(Regex("""^hosts:\s*.*""")) -> "hosts:          files dns"
                else -> line
            }
        }.trimEnd() + "\n"
        if (updated != text) {
            nss.writeText(updated)
            Log.i(ContainerRestoreEngine.TAG, "ensureNssFilesFirst: passwd/group → files")
        }
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "ensureNssFilesFirst: ${e.message}")
    }
}

/**
 * Remove managed uid0 guest aliases so getpwuid(0) is root again.
 *
 * I-02: when [user] is given, also strips UNMANAGED duplicate alias lines
 * (`user:x:0:0:…`) left by older builds — sudoer/restricted modes must never
 * have a uid0 alias for the real account, or `su -l <user>` would silently
 * stay root (requirement: no alias outside root mode).
 */
internal fun ContainerRestoreEngine.restorePasswdRootIdentity(rootfs: File, user: String? = null) {
    val passwd = File(rootfs, "etc/passwd")
    if (!passwd.isFile) return
    try {
        val marker = "# openvm-uid0-alias"
        val lines = passwd.readLines()
        val cleaned = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.trim() == marker || line.trim().startsWith("$marker ")) {
                i++
                if (i < lines.size) {
                    val next = lines[i]
                    val parts = next.split(':')
                    if (parts.size >= 3 && parts[2] == "0" && parts[0] != "root") {
                        i++
                        continue
                    }
                }
                continue
            }
            // Also strip unmanaged uid0 duplicates for the session user (I-02):
            // only exact-name matches; system accounts are never touched.
            val parts = line.split(':')
            val unmanagedAlias = user != null &&
                parts.size >= 3 && parts[0] == user && parts[2] == "0"
            if (unmanagedAlias) {
                i++
                continue
            }
            cleaned.add(line)
            i++
        }
        passwd.writeText(cleaned.joinToString("\n").trimEnd() + "\n")
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "restorePasswdRootIdentity: ${e.message}")
    }
}

/**
 * Look up uid:gid for [username] from guest /etc/passwd.
 * Prefers the non-zero (real) uid when a uid0 alias exists.
 */
fun ContainerRestoreEngine.detectGuestUidGid(rootfs: File, username: String): Pair<Int, Int>? {
    if (username.isBlank()) return null
    if (username == "root") return 0 to 0
    try {
        val passwd = File(rootfs, "etc/passwd")
        if (!passwd.isFile) return 1000 to 1000
        // Prefer real (non-zero) uid when a uid0 display alias also exists
        var zeroMatch: Pair<Int, Int>? = null
        for (line in passwd.readLines()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val parts = line.split(':')
            if (parts.size >= 4 && parts[0] == username) {
                val uid = parts[2].toIntOrNull() ?: continue
                val gid = parts[3].toIntOrNull() ?: continue
                if (uid != 0) return uid to gid
                zeroMatch = uid to gid
            }
        }
        if (zeroMatch != null) return zeroMatch
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "detectGuestUidGid: ${e.message}")
    }
    // Common default for first desktop user when passwd line is missing
    return if (username != "root") 1000 to 1000 else 0 to 0
}

/**
 * Detect the primary non-root guest username from a rootfs.
 *
 * Ground truth for who the desktop/terminal should present as:
 *  1. First real home under /home (prefer OpenVM if present)
 *  2. Lowest UID ≥ 1000 in /etc/passwd (skip nobody)
 *
 * Returns null when only root (or no usable user) is present.
 */
fun ContainerRestoreEngine.detectGuestUsername(rootfs: File): String? {
    try {
        val home = File(rootfs, "home")
        if (home.isDirectory) {
            val homes = home.listFiles()
                ?.filter { it.isDirectory && it.name.isNotBlank() && !it.name.startsWith(".") }
                ?.sortedBy { it.name.lowercase() }
                .orEmpty()
            homes.firstOrNull { it.name.equals("OpenVM", ignoreCase = true) }
                ?.let { return it.name }
            homes.firstOrNull()?.let { return it.name }
        }
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "detectGuestUsername /home scan: ${e.message}")
    }

    try {
        val passwd = File(rootfs, "etc/passwd")
        if (passwd.isFile) {
            val candidates = mutableListOf<Pair<Int, String>>()
            passwd.forEachLine { line ->
                if (line.isBlank() || line.startsWith("#")) return@forEachLine
                val parts = line.split(':')
                if (parts.size < 6) return@forEachLine
                val name = parts[0]
                val uid = parts[2].toIntOrNull() ?: return@forEachLine
                if (uid >= 1000 && name != "nobody" && name != "nfsnobody" && !name.startsWith("nixbld")) {
                    candidates.add(uid to name)
                }
            }
            candidates.minByOrNull { it.first }?.let { return it.second }
        }
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "detectGuestUsername /etc/passwd: ${e.message}")
    }
    return null
}

/**
 * Resolve the username that should own GUI/terminal sessions for [rootfs],
 * and persist it onto the container config when it differs.
 *
 * Priority: filesystem detection → embedded/current config (if non-root) → fallback.
 */
fun ContainerRestoreEngine.syncContainerUsername(
    rootfs: File,
    containerId: String,
    containerManager: ContainerManager,
    fallback: String = "OpenVM",
    onLog: (String) -> Unit = {}
): String {
    val current = containerManager.getContainer(containerId)
    val detected = detectGuestUsername(rootfs)
    val configUser = current?.username?.trim().orEmpty()

    val resolved = when {
        !detected.isNullOrBlank() -> detected
        configUser.isNotBlank() && configUser != "root" -> configUser
        configUser.isNotBlank() -> configUser
        else -> fallback
    }

    if (current != null && current.username != resolved) {
        containerManager.updateContainer(current.copy(username = resolved))
        onLog("ℹ Guest user set to '$resolved' (config had '${current.username}')")
        Log.i(ContainerRestoreEngine.TAG, "syncContainerUsername $containerId: ${current.username} → $resolved (detected=$detected)")
    }
    // Always (re)install guest identity files so restore/install cannot leave root@ prompts.
    applySessionIdentity(rootfs, resolved, onLog)
    return resolved
}

/**
 * Apply .openvm_config.json embedded in the backup (if present).
 * Returns true if metadata was found and applied (or safely ignored).
 *
 * After metadata, always re-sync username from the real rootfs so a stale
 * or missing "username" field cannot force root for GUI/terminal sessions.
 *
 * @param importGpuSettings When false (catalog / golden-image install), skip
 *   gpu_driver_mode and hw_accel from the tarball. Production installs download
 *   prebuilt distro+DE images from GitHub; those images often bake the bake-host
 *   GPU mode (zink/llvmpipe). Live GPU selection is device prefs + dri probe.
 *   User backup restore keeps importGpuSettings=true so their choice returns.
 */
fun ContainerRestoreEngine.applyEmbeddedMetadata(
    rootfs: File,
    containerId: String,
    containerManager: ContainerManager,
    importGpuSettings: Boolean = true,
    onLog: (String) -> Unit = {}
) {
    var meta = File(rootfs, ".openvm_config.json")
    if (!meta.exists()) meta = File(rootfs, ".openvm_config.json")
    if (!meta.exists()) meta = File(rootfs, "etc/openvm_config.json")
    if (!meta.exists()) meta = File(rootfs, "tmp/.openvm_config.json")
    if (!meta.exists()) {
        // Still fix username from the extracted filesystem
        syncContainerUsername(rootfs, containerId, containerManager, onLog = onLog)
        return
    }

    try {
        val metadata = JSONObject(meta.readText())
        val configJson = metadata.optJSONObject("config")
        val settingsJson = metadata.optJSONObject("settings")

        if (configJson != null) {
            val restoredConfig = ContainerConfig.fromJson(configJson)
            val current = containerManager.getContainer(containerId)
            if (current != null) {
                // Catalog installs (importGpuSettings=false): the user just
                // went through the install wizard seconds ago — their identity
                // choices (username / defaultUser / session identity) must win
                // over whatever account the image happened to bake in.
                // Backup restores keep adopting the image config (it IS the
                // user's own container coming back).
                val catalogInstall = !importGpuSettings
                // Keep wizard id / install flag; adopt image identity fields carefully.
                // Prefer a non-root username from either side so we never wipe a good user.
                val preferredUser = when {
                    restoredConfig.username.isNotBlank() && restoredConfig.username != "root" ->
                        restoredConfig.username
                    current.username.isNotBlank() && current.username != "root" ->
                        current.username
                    else -> restoredConfig.username.ifBlank { current.username }
                }
                val base = if (catalogInstall) {
                    restoredConfig.copy(
                        username = current.username,
                        defaultUser = current.defaultUser,
                        userType = current.userType,
                        defaultShell = current.defaultShell,
                        accountProvisioned = current.accountProvisioned,
                        rootPasswordSet = current.rootPasswordSet
                    )
                } else {
                    restoredConfig
                }
                containerManager.updateContainer(
                    base.copy(
                        id = current.id,
                        isInstalled = true,
                        name = current.name.ifBlank { restoredConfig.name },
                        username = if (catalogInstall) current.username else preferredUser
                    )
                )
            }
        }

        if (settingsJson != null && containerId.isNotEmpty()) {
            val prefsName = "container_${containerId}_settings"
            val editor = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
            val keys = settingsJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key == GuestAccountManager.PREF_GUEST_PASSWORD) {
                    // Never import a password from the image — a pending
                    // wizard password may already live in these prefs and the
                    // image's baked one would silently clobber or leak it.
                    onLog("Skipping image $key (credential keys are never imported)")
                    continue
                }
                val value = settingsJson.get(key)
                when (key) {
                    "res_scale_pct" -> {
                        val intVal = when (value) {
                            is Number -> value.toInt()
                            is String -> value.toIntOrNull() ?: 100
                            else -> 100
                        }
                        editor.putInt(key, intVal)
                    }
                    "res_scale", "vnc_quality", "vnc_compression" -> {
                        val floatVal = when (value) {
                            is Number -> value.toFloat()
                            is String -> value.toFloatOrNull() ?: 0f
                            else -> 0f
                        }
                        editor.putFloat(key, floatVal)
                    }
                    "hw_accel" -> {
                        if (!importGpuSettings) {
                            onLog("Skipping image hw_accel (GPU mode is device-local for catalog installs)")
                            continue
                        }
                        val boolVal = when (value) {
                            is Boolean -> value
                            is String -> value.toBoolean()
                            is Number -> value.toInt() != 0
                            else -> false
                        }
                        editor.putBoolean(key, boolVal)
                    }
                    "big_screen_ready" -> {
                        val boolVal = when (value) {
                            is Boolean -> value
                            is String -> value.toBoolean()
                            is Number -> value.toInt() != 0
                            else -> false
                        }
                        editor.putBoolean(key, boolVal)
                    }
                    "gpu_driver_mode" -> {
                        if (!importGpuSettings) {
                            onLog("Skipping image gpu_driver_mode (use Auto / container settings)")
                            continue
                        }
                        editor.putString(key, value.toString())
                    }
                    "orientation", "gui_mode", "vnc_scaling", "vnc_password",
                    "setup_name" -> {
                        editor.putString(key, value.toString())
                    }
                    else -> {
                        when (value) {
                            is Boolean -> editor.putBoolean(key, value)
                            is Double -> editor.putFloat(key, value.toFloat())
                            is Float -> editor.putFloat(key, value)
                            is Int -> editor.putInt(key, value)
                            is Long -> editor.putLong(key, value)
                            is String -> editor.putString(key, value)
                        }
                    }
                }
            }
            // commit() so setupDisplayConfig / setupGpuEnvConfig see prefs immediately
            // (catalog finalize and GUI prep run in the same flow).
            editor.commit()

            val bootstrap = Bootstrap(context)
            val restoredPrefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            if (restoredPrefs.getBoolean("hw_accel", false) && !bootstrap.isHardwareAccelSupported()) {
                onLog("⚠ HW Acceleration disabled: Not supported on this device.")
                restoredPrefs.edit().putBoolean("hw_accel", false).commit()
            }
        }

        meta.delete()
        onLog("✓ Container settings restored.")
    } catch (e: Exception) {
        Log.w(ContainerRestoreEngine.TAG, "metadata apply failed: ${e.message}")
        onLog("! Failed to restore metadata: ${e.message}")
    }

    // Always reconcile username with real /home + /etc/passwd so GUI/terminal
    // never stay on "root" when the image has a normal user (e.g. OpenVM).
    syncContainerUsername(rootfs, containerId, containerManager, onLog = onLog)
}

internal fun ContainerRestoreEngine.directorySizeBytes(dir: File): Long {
    var size = 0L
    val stack = java.util.ArrayDeque<File>()
    stack.push(dir)
    val rootPath = dir.absolutePath
    while (stack.isNotEmpty()) {
        val current = stack.pop()
        try {
            if (java.nio.file.Files.isSymbolicLink(current.toPath())) continue
        } catch (_: Exception) {
        }

        val relPath = current.absolutePath.substringAfter(rootPath).trimStart('/')
        if (relPath.startsWith("tmp") ||
            relPath.startsWith("run") ||
            relPath.startsWith("proc") ||
            relPath.startsWith("sys") ||
            relPath.startsWith("dev") ||
            relPath.startsWith("var/run")
        ) {
            continue
        }

        val files = current.listFiles() ?: continue
        for (f in files) {
            try {
                if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue
            } catch (_: Exception) {
            }
            val fRel = f.absolutePath.substringAfter(rootPath).trimStart('/')
            if (fRel.startsWith("tmp") ||
                fRel.startsWith("run") ||
                fRel.startsWith("proc") ||
                fRel.startsWith("sys") ||
                fRel.startsWith("dev") ||
                fRel.startsWith("var/run")
            ) {
                continue
            }
            if (f.isDirectory) stack.push(f) else size += f.length()
        }
    }
    return size
}
