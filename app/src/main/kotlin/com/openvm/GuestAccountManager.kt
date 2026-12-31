package com.openvm

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Guest account + privilege-mode management (subagent I-02).
 *
 * HONESTY NOTE (documented for users in the Accounts UI):
 * OpenVM runs every guest process inside PRoot under a single Android app UID
 * with NO_NEW_PRIVS. "root", "sudoer" and "restricted" are therefore emulated
 * per-process credentials, NOT kernel isolation:
 *  - root       : session = `proot -0` fake root (legacy behavior; passwd uid0
 *                 display alias so whoami/PS1 show the guest name).
 *  - sudoer     : session = `proot -0` then `su -l <defaultUser>`; PRoot
 *                 virtualizes credentials per process so su works (same trick
 *                 as proot-distro). sudo shim elevates via `su root -c`.
 *  - restricted : session = `proot -i 1000:1000`, no sudo shim installed, so
 *                 apt/dpkg refuse on their own. Still emulation, not security.
 *
 * All mutating operations exec inside the guest as (fake) root through
 * ProotRunner — the same shell-exec pattern used by GuiRootfsPrep.
 */
object GuestAccountManager {

    private const val TAG = "GuestAccountManager"

    /** Default account name for new installs (wizard may override via config). */
    const val DEFAULT_GUEST_USER = "openvm"

    /** Container pref key the wizard (I-04) may write with the chosen password
     *  before install. Consumed (and removed) by provisioning — never logged. */
    const val PREF_GUEST_PASSWORD = "guest_password"

    /** Marker file (inside the rootfs) making provisioning idempotent. */
    const val PROVISION_MARKER = "var/lib/openvm/account_provisioned_v1"

    /** Common supplemental groups (only added when they already exist). */
    val SUPPLEMENTAL_GROUPS = listOf("wheel", "users", "audio", "video")

    // ── Public result / model types ─────────────────────────────────────────

    data class GuestUser(
        val name: String,
        val uid: Int,
        val gid: Int,
        val home: String,
        val shell: String,
        /** Supplemental group names parsed from /etc/group. */
        val groups: List<String>
    )

    data class AccountResult(
        val ok: Boolean,
        val message: String,
        /** True when at least one step executed but a later step degraded. */
        val degraded: Boolean = false
    )

    // ── Mode resolution ─────────────────────────────────────────────────────

    /**
     * Normalized identity mode stored on the config ("sudoer"|"root"|"restricted").
     * Anything unknown degrades to "sudoer" (product default).
     */
    fun identityModeFor(config: ContainerConfig?): String {
        val mode = config?.identityMode?.trim()?.lowercase().orEmpty()
        return when (mode) {
            ContainerConfig.IDENTITY_MODE_ROOT -> ContainerConfig.IDENTITY_MODE_ROOT
            ContainerConfig.IDENTITY_MODE_RESTRICTED -> ContainerConfig.IDENTITY_MODE_RESTRICTED
            else -> ContainerConfig.IDENTITY_MODE_SUDOER
        }
    }

    /**
     * Mode actually usable for the NEXT session launch.
     *
     * "sudoer"/"restricted" require a real uid>=1000 account. Until
     * provisioning has run (legacy installs updated in place), sessions
     * gracefully degrade to legacy root-style behavior so nothing breaks —
     * provisioning flips the container onto the requested mode.
     */
    fun effectiveIdentityModeFor(context: Context, config: ContainerConfig?): String {
        val mode = identityModeFor(config)
        if (mode == ContainerConfig.IDENTITY_MODE_ROOT) return mode
        val rootfs = rootfsFor(context, config) ?: return ContainerConfig.IDENTITY_MODE_ROOT
        val defaultUser = config?.defaultUser?.trim().orEmpty()
        val hasRealUser = config?.accountProvisioned == true ||
            (defaultUser.isNotEmpty() && hasRealUidUser(rootfs, defaultUser))
        if (!hasRealUser) {
            Log.i(TAG, "identityMode ${mode} requested but no real account yet → degrade to root")
            return ContainerConfig.IDENTITY_MODE_ROOT
        }
        return mode
    }

    /** True when [rootfs]/etc/passwd has a real (uid>=1000) entry for [user]. */
    fun hasRealUidUser(rootfs: File, user: String): Boolean {
        if (user.isBlank()) return false
        return try {
            val passwd = File(rootfs, "etc/passwd")
            if (!passwd.isFile) return false
            passwd.readLines().any { line ->
                if (line.isBlank() || line.startsWith("#")) return@any false
                val parts = line.split(':')
                parts.size >= 4 && parts[0] == user && (parts[2].toIntOrNull() ?: -1) >= 1000
            }
        } catch (e: Exception) {
            Log.w(TAG, "hasRealUidUser: ${e.message}")
            false
        }
    }

    // ── Container / rootfs lookup helpers ───────────────────────────────────

    /** Find the container whose rootfs directory matches [rootfs] (canonical path compare). */
    fun findContainerByRootfs(context: Context, rootfs: File): ContainerConfig? {
        return try {
            val target = rootfs.canonicalFile
            val manager = ContainerManager(context)
            manager.getContainers().firstOrNull {
                File(manager.getContainerRootfsPath(it.id)).canonicalFile == target
            }
        } catch (e: Exception) {
            Log.w(TAG, "findContainerByRootfs: ${e.message}")
            null
        }
    }

    private fun rootfsFor(context: Context, config: ContainerConfig?): File? {
        if (config == null) return null
        return try {
            val f = File(ContainerManager(context).getContainerRootfsPath(config.id))
            if (f.isDirectory) f else null
        } catch (e: Exception) {
            Log.w(TAG, "rootfsFor: ${e.message}")
            null
        }
    }

    // ── Validation ──────────────────────────────────────────────────────────

    /** POSIX-safe account name (lowercase, 1-32 chars, no reserved names). */
    fun isAcceptableUsername(name: String): Boolean {
        val n = name.trim().lowercase()
        if (!Regex("^[a-z_][a-z0-9_-]{0,31}$").matches(n)) return false
        val reserved = setOf(
            "root", "daemon", "bin", "sys", "adm", "lp", "sync", "shutdown",
            "halt", "mail", "news", "uucp", "operator", "man", "nobody",
            "systemd", "sshd", "dbus", "messagebus"
        )
        return n !in reserved
    }

    /** Hostname: RFC-1123-ish, safe for /etc/hostname. */
    fun isAcceptableHostname(hostname: String): Boolean =
        Regex("^[a-zA-Z0-9]([a-zA-Z0-9.-]{0,61}[a-zA-Z0-9])?$").matches(hostname.trim()) &&
            hostname.trim() != "localhost"

    /**
     * Password policy for the emulated environment. Colons break the
     * `user:password` chpasswd format and newline chars break shell transport;
     * both are rejected up front. Empty passwords are allowed and mean
     * "passwordless" (cleared hash) — see setPassword.
     */
    fun isAcceptablePassword(password: String): Boolean =
        !password.contains(':') && !password.contains('\n') && !password.contains('\r') &&
            !password.contains('\u0000') && password.length <= 128

    /** Quote [s] for safe single-quoted interpolation into a POSIX shell string. */
    fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    // ── Guest exec (proot root pattern from GuiRootfsPrep) ──────────────────

    /**
     * Run [command] inside the guest rootfs as (emulated) root.
     * Every output line is forwarded to [onLog]; returns the guest exit code
     * (-1 when the exec could not start at all).
     */
    fun runGuestRoot(
        context: Context,
        rootfs: File,
        command: String,
        onLog: (String) -> Unit = {}
    ): Int {
        return try {
            val runner = ProotRunner(context, onLog, ProotBinary.Purpose.SETUP)
            runner.executeCommand(rootfs.absolutePath, command)
        } catch (e: Exception) {
            onLog("! guest exec failed: ${e.message}")
            Log.e(TAG, "runGuestRoot failed", e)
            -1
        }
    }

    // ── Read-only inspection ─────────────────────────────────────────────────

    /**
     * Parse the guest /etc/passwd (+ /etc/group) for manageable accounts:
     * root (uid 0) and every real user with uid >= 1000 (system users skipped).
     */
    fun listUsers(context: Context, containerId: String): List<GuestUser> {
        val rootfs = File(ContainerManager(context).getContainerRootfsPath(containerId))
        return listUsers(rootfs)
    }

    fun listUsers(rootfs: File): List<GuestUser> {
        val out = mutableListOf<GuestUser>()
        try {
            val passwd = File(rootfs, "etc/passwd")
            if (!passwd.isFile) return out
            // user -> supplemental groups
            val groupsByUser = mutableMapOf<String, MutableList<String>>()
            val groupFile = File(rootfs, "etc/group")
            if (groupFile.isFile) {
                groupFile.readLines().forEach { line ->
                    if (line.isBlank() || line.startsWith("#")) return@forEach
                    val parts = line.split(':')
                    if (parts.size < 4) return@forEach
                    val members = parts[3].split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    members.forEach { m ->
                        groupsByUser.getOrPut(m) { mutableListOf() }.add(parts[0])
                    }
                }
            }
            passwd.readLines().forEach { line ->
                if (line.isBlank() || line.startsWith("#")) return@forEach
                val parts = line.split(':')
                if (parts.size < 7) return@forEach
                val name = parts[0]
                val uid = parts[2].toIntOrNull() ?: return@forEach
                val gid = parts[3].toIntOrNull() ?: return@forEach
                val isRoot = name == "root" && uid == 0
                val isReal = uid >= 1000 &&
                    name != "nobody" && name != "nfsnobody" && !name.startsWith("nixbld")
                if (!isRoot && !isReal) return@forEach
                out.add(
                    GuestUser(
                        name = name,
                        uid = uid,
                        gid = gid,
                        home = parts[5],
                        shell = parts[6],
                        groups = groupsByUser[name]?.sorted() ?: emptyList()
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "listUsers: ${e.message}")
        }
        return out.sortedWith(compareBy({ if (it.uid == 0) 0 else 1 }, { it.name }))
    }

    /** Root password state parsed from /etc/shadow: "set" | "empty" | "locked" | "missing". */
    fun rootPasswordState(rootfs: File): String {
        return try {
            val shadow = File(rootfs, "etc/shadow")
            if (!shadow.isFile) return "missing"
            val line = shadow.readLines().firstOrNull { it.startsWith("root:") } ?: return "missing"
            val hash = line.split(':').getOrNull(1) ?: return "missing"
            when {
                hash.isEmpty() -> "empty"
                hash.startsWith("!") || hash.startsWith("*") -> "locked"
                else -> "set"
            }
        } catch (e: Exception) {
            Log.w(TAG, "rootPasswordState: ${e.message}")
            "missing"
        }
    }

    // ── Script builders (executed as guest root via ProotRunner) ─────────────

    /**
     * Create [user] with a real uid (first free >= 1000) and [shell].
     * Per-distro fallback chain (audited: debian-minimal & alpine-minimal ship
     * no uid>=1000 user and no real sudo):
     *   useradd -m -u UID -s SHELL      (shadow/util-linux — Debian family)
     *   → busybox adduser -D -u UID -s  (Alpine)
     *   → adduser (Debian perl script syntax as a last resort)
     */
    fun buildCreateUserScript(user: String, shell: String): String {
        val u = shellQuote(user)
        val sh = shellQuote(shell)
        return """
            set +e
            u=$u
            sh=$sh
            if id "${'$'}u" >/dev/null 2>&1; then
              echo "OK_USER_EXISTS uid=${'$'}(id -u "${'$'}u" 2>/dev/null)"
              exit 0
            fi
            uid=""
            c=1000
            while [ "${'$'}c" -le 1010 ]; do
              if ! grep -q "^[^:]*:[^:]*:${'$'}c:" /etc/passwd 2>/dev/null; then uid="${'$'}c"; break; fi
              c=$((c+1))
            done
            [ -z "${'$'}uid" ] && uid=1000
            made=0
            if command -v useradd >/dev/null 2>&1; then
              useradd -m -u "${'$'}uid" -s "${'$'}sh" "${'$'}u" 2>&1
              ec=${'$'}?
              echo "useradd exit=${'$'}ec"
              [ "${'$'}ec" -eq 0 ] && made=1
            fi
            if [ "${'$'}made" -ne 1 ] && command -v busybox >/dev/null 2>&1; then
              busybox adduser -D -u "${'$'}uid" -s "${'$'}sh" "${'$'}u" 2>&1
              ec=${'$'}?
              echo "busybox adduser exit=${'$'}ec"
              [ "${'$'}ec" -eq 0 ] && made=1
            fi
            if [ "${'$'}made" -ne 1 ] && command -v adduser >/dev/null 2>&1; then
              adduser --disabled-password --gecos "" --shell "${'$'}sh" --uid "${'$'}uid" "${'$'}u" 2>&1
              ec=${'$'}?
              echo "adduser exit=${'$'}ec"
              [ "${'$'}ec" -eq 0 ] && made=1
            fi
            if [ "${'$'}made" -ne 1 ]; then
              echo "! CREATE_USER_FAILED no useradd/adduser tool usable"
              exit 1
            fi
            if [ ! -d "/home/${'$'}u" ]; then
              mkdir -p "/home/${'$'}u"
              cp -a /etc/skel/. "/home/${'$'}u/" 2>/dev/null
              chown -R "${'$'}uid":"${'$'}uid" "/home/${'$'}u" 2>/dev/null
              echo "manual home exit=${'$'}?"
            fi
            if [ -f /etc/shells ] && ! grep -qx "${'$'}sh" /etc/shells 2>/dev/null; then
              echo "${'$'}sh" >> /etc/shells
            fi
            for g in ${SUPPLEMENTAL_GROUPS.joinToString(" ")}; do
              if grep -q "^${'$'}g:" /etc/group 2>/dev/null; then
                if command -v usermod >/dev/null 2>&1; then
                  usermod -aG "${'$'}g" "${'$'}u" 2>/dev/null
                  echo "usermod -aG ${'$'}g exit=${'$'}?"
                elif command -v addgroup >/dev/null 2>&1; then
                  addgroup "${'$'}u" "${'$'}g" 2>/dev/null
                  echo "addgroup ${'$'}u ${'$'}g exit=${'$'}?"
                fi
              fi
            done
            echo "OK_USER_CREATED ${'$'}u uid=${'$'}uid"
            exit 0
        """.trimIndent() + "\n"
    }

    /**
     * Set (or clear, when empty) [user]'s password.
     * chpasswd first (both Debian and busybox ship it); manual hash fallback
     * via cryptpw/mkpasswd/openssl + direct /etc/shadow edit. Every fallback
     * result is logged so "works/broken" is visible in install logs.
     */
    fun buildSetPasswordScript(user: String, password: String): String {
        val u = shellQuote(user)
        val pw = shellQuote(password)
        return """
            set +e
            u=$u
            pw=$pw
            if [ -z "${'$'}pw" ]; then
              if command -v passwd >/dev/null 2>&1; then
                passwd -d "${'$'}u" >/dev/null 2>&1
                ec=${'$'}?
                echo "passwd -d exit=${'$'}ec"
                [ "${'$'}ec" -eq 0 ] && { echo "OK_PASSWORD_CLEARED ${'$'}u"; exit 0; }
              fi
              if [ -f /etc/shadow ]; then
                sed -i "s|^${'$'}u:[^:]*:|${'$'}u::|" /etc/shadow 2>/dev/null
                echo "shadow clear exit=${'$'}?"
              fi
              echo "OK_PASSWORD_CLEARED ${'$'}u"
              exit 0
            fi
            if command -v chpasswd >/dev/null 2>&1; then
              printf '%s:%s\n' "${'$'}u" "${'$'}pw" | chpasswd 2>&1
              ec=${'$'}?
              echo "chpasswd exit=${'$'}ec"
              [ "${'$'}ec" -eq 0 ] && { echo "OK_PASSWORD_SET ${'$'}u chpasswd"; exit 0; }
            fi
            hash=$(cryptpw -m sha512 "${'$'}pw" 2>/dev/null)
            [ -z "${'$'}hash" ] && hash=$(cryptpw "${'$'}pw" 2>/dev/null)
            [ -z "${'$'}hash" ] && hash=$(mkpasswd -m sha-512 "${'$'}pw" 2>/dev/null)
            [ -z "${'$'}hash" ] && hash=$(openssl passwd -6 "${'$'}pw" 2>/dev/null)
            if [ -n "${'$'}hash" ] && [ -f /etc/shadow ]; then
              sed -i "s|^${'$'}u:[^:]*:|${'$'}u:${'$'}hash:|" /etc/shadow 2>/dev/null
              ec=${'$'}?
              echo "manual hash shadow exit=${'$'}ec"
              [ "${'$'}ec" -eq 0 ] && { echo "OK_PASSWORD_SET ${'$'}u manualhash"; exit 0; }
              echo "! SET_PASSWORD_FAILED shadow edit failed for ${'$'}u"
              exit 1
            fi
            echo "! SET_PASSWORD_FAILED no chpasswd/cryptpw/mkpasswd/openssl available"
            exit 1
        """.trimIndent() + "\n"
    }

    /** userdel → deluser (Debian) → busybox deluser; home kept unless [removeHome]. */
    fun buildDeleteUserScript(user: String, removeHome: Boolean): String {
        val u = shellQuote(user)
        val rm = if (removeHome) "1" else "0"
        return """
            set +e
            u=$u
            rmhome=$rm
            if ! id "${'$'}u" >/dev/null 2>&1; then
              echo "OK_USER_ABSENT ${'$'}u"
              exit 0
            fi
            uid_of=$(id -u "${'$'}u" 2>/dev/null)
            if [ "${'$'}uid_of" = "0" ]; then
              echo "! DELETE_USER_REFUSED uid0 account"
              exit 1
            fi
            home=$(awk -F: -v n="${'$'}u" '${'$'}1==n {print ${'$'}6}' /etc/passwd 2>/dev/null)
            ec=1
            if command -v userdel >/dev/null 2>&1; then
              if [ "${'$'}rmhome" = "1" ]; then userdel -r "${'$'}u" 2>&1; else userdel "${'$'}u" 2>&1; fi
              ec=${'$'}?
              echo "userdel exit=${'$'}ec"
            elif command -v deluser >/dev/null 2>&1 && ! readlink -f "$(command -v deluser)" 2>/dev/null | grep -q busybox; then
              if [ "${'$'}rmhome" = "1" ]; then deluser --remove-home "${'$'}u" 2>&1; else deluser "${'$'}u" 2>&1; fi
              ec=${'$'}?
              echo "deluser exit=${'$'}ec"
            elif command -v busybox >/dev/null 2>&1; then
              busybox deluser "${'$'}u" 2>&1
              ec=${'$'}?
              echo "busybox deluser exit=${'$'}ec"
              if [ "${'$'}rmhome" = "1" ] && [ -n "${'$'}home" ] && [ "${'$'}ec" -eq 0 ]; then
                rm -rf "${'$'}home"
                echo "home removed exit=${'$'}?"
              fi
            else
              echo "! DELETE_USER_FAILED no userdel/deluser tool"
              exit 1
            fi
            if [ "${'$'}ec" -ne 0 ]; then
              echo "! DELETE_USER_FAILED exit=${'$'}ec"
              exit "${'$'}ec"
            fi
            if [ "${'$'}rmhome" != "1" ] && [ -n "${'$'}home" ] && [ -d "${'$'}home" ]; then
              chmod 700 "${'$'}home" 2>/dev/null
              echo "OK_HOME_KEPT ${'$'}home"
            fi
            echo "OK_USER_DELETED ${'$'}u"
            exit 0
        """.trimIndent() + "\n"
    }

    /** gpasswd -a/-d → addgroup/delgroup fallback for one membership change. */
    fun buildGroupScript(user: String, group: String, add: Boolean): String {
        val u = shellQuote(user)
        val g = shellQuote(group)
        val action = if (add) "add" else "remove"
        return """
            set +e
            u=$u
            g=$g
            action=$action
            if ! grep -q "^${'$'}g:" /etc/group 2>/dev/null; then
              echo "! GROUP_MISSING ${'$'}g"
              exit 1
            fi
            if ! id "${'$'}u" >/dev/null 2>&1; then
              echo "! USER_MISSING ${'$'}u"
              exit 1
            fi
            if [ "${'$'}action" = "add" ]; then
              if command -v gpasswd >/dev/null 2>&1; then
                gpasswd -a "${'$'}u" "${'$'}g" 2>&1
                ec=${'$'}?
                echo "gpasswd -a exit=${'$'}ec"
              elif command -v addgroup >/dev/null 2>&1; then
                addgroup "${'$'}u" "${'$'}g" 2>&1
                ec=${'$'}?
                echo "addgroup exit=${'$'}ec"
              else
                echo "! GROUP_TOOL_MISSING"
                exit 1
              fi
            else
              if command -v gpasswd >/dev/null 2>&1; then
                gpasswd -d "${'$'}u" "${'$'}g" 2>&1
                ec=${'$'}?
                echo "gpasswd -d exit=${'$'}ec"
              elif command -v delgroup >/dev/null 2>&1; then
                delgroup "${'$'}u" "${'$'}g" 2>&1 || busybox delgroup "${'$'}u" "${'$'}g" 2>&1
                ec=${'$'}?
                echo "delgroup exit=${'$'}ec"
              else
                echo "! GROUP_TOOL_MISSING"
                exit 1
              fi
            fi
            [ "${'$'}ec" -eq 0 ] && echo "OK_GROUP_${'$'}action" || echo "! GROUP_FAILED exit=${'$'}ec"
            exit "${'$'}ec"
        """.trimIndent() + "\n"
    }

    /** /etc/hostname + /etc/hosts 127.0.1.1 — only called with validated names. */
    fun buildSetHostnameScript(hostname: String): String {
        val h = shellQuote(hostname)
        return """
            set +e
            h=$h
            echo "${'$'}h" > /etc/hostname 2>/dev/null
            echo "hostname file exit=${'$'}?"
            hostname "${'$'}h" 2>/dev/null
            if [ -f /etc/hosts ]; then
              if grep -q '^127\.0\.1\.1' /etc/hosts 2>/dev/null; then
                sed -i "s|^127\.0\.1\.1.*|127.0.1.1${'\t'}${'$'}h|" /etc/hosts
                echo "hosts 127.0.1.1 exit=${'$'}?"
              else
                printf '127.0.1.1\t%s\n' "${'$'}h" >> /etc/hosts
                echo "hosts 127.0.1.1 append exit=${'$'}?"
              fi
            fi
            echo "OK_HOSTNAME ${'$'}h"
            exit 0
        """.trimIndent() + "\n"
    }

    // ── High-level operations (all idempotent, log every step) ───────────────

    /**
     * Create a new guest account. Refuses the default user name of the
     * container, root, and system-reserved names.
     */
    fun createUser(
        context: Context,
        containerId: String,
        name: String,
        password: String?,
        shell: String? = null,
        onLog: (String) -> Unit = {}
    ): AccountResult {
        val user = name.trim().lowercase()
        if (!isAcceptableUsername(user)) {
            return AccountResult(false, "Invalid user name '$name' (use lowercase letters, digits, _ or -)")
        }
        if (password != null && !isAcceptablePassword(password)) {
            return AccountResult(false, "Invalid password (colons and newlines are not allowed)")
        }
        val rootfs = File(ContainerManager(context).getContainerRootfsPath(containerId))
        val shellPath = resolveShell(rootfs, shell)
        val rc = runGuestRoot(context, rootfs, buildCreateUserScript(user, shellPath), onLog)
        if (rc != 0) {
            return AccountResult(false, "Failed to create '$user' (exit $rc)")
        }
        val pwRc = runGuestRoot(context, rootfs, buildSetPasswordScript(user, password.orEmpty()), onLog)
        if (pwRc != 0) {
            return AccountResult(
                true,
                "User '$user' created but password step failed (exit $pwRc)",
                degraded = true
            )
        }
        onLog("✓ User '$user' created (shell $shellPath)")
        return AccountResult(true, "User '$user' created")
    }

    /**
     * Delete [name]. The home directory is preserved (mode 700) unless
     * [removeHome] is explicitly confirmed by the user.
     */
    fun deleteUser(
        context: Context,
        containerId: String,
        name: String,
        removeHome: Boolean = false,
        onLog: (String) -> Unit = {}
    ): AccountResult {
        val user = name.trim().lowercase()
        if (user == "root" || user.isBlank()) {
            return AccountResult(false, "Refusing to delete '$name'")
        }
        val manager = ContainerManager(context)
        val config = manager.getContainer(containerId)
        if (config?.defaultUser == user) {
            return AccountResult(false, "'$user' is the default user — change the default first")
        }
        val users = listUsers(context, containerId).filter { it.uid >= 1000 }
        if (users.size <= 1 && users.any { it.name == user }) {
            return AccountResult(false, "Cannot delete the last remaining user")
        }
        val rootfs = File(manager.getContainerRootfsPath(containerId))
        val rc = runGuestRoot(context, rootfs, buildDeleteUserScript(user, removeHome), onLog)
        return if (rc == 0) {
            onLog("✓ User '$user' deleted (home ${if (removeHome) "removed" else "kept"})")
            AccountResult(true, "User '$user' deleted")
        } else {
            AccountResult(false, "Failed to delete '$user' (exit $rc)")
        }
    }

    /**
     * Set [password] for [user]. Empty password clears the hash (passwordless —
     * the documented PRoot-emulation policy). [alsoSetRoot] mirrors the same
     * password onto root so `su root` elevation works with one credential.
     */
    fun setPassword(
        context: Context,
        containerId: String,
        user: String,
        password: String,
        alsoSetRoot: Boolean = false,
        onLog: (String) -> Unit = {}
    ): AccountResult {
        if (!isAcceptablePassword(password)) {
            return AccountResult(false, "Invalid password (colons and newlines are not allowed)")
        }
        val manager = ContainerManager(context)
        val rootfs = File(manager.getContainerRootfsPath(containerId))
        val target = user.trim().lowercase()
        if (target != "root" && listUsers(rootfs).none { it.name == target }) {
            return AccountResult(false, "User '$user' does not exist")
        }
        val rc = runGuestRoot(context, rootfs, buildSetPasswordScript(target, password), onLog)
        if (rc != 0) return AccountResult(false, "Password change failed for '$target' (exit $rc)")
        var rootSet = false
        if (alsoSetRoot && target != "root") {
            val rootRc = runGuestRoot(context, rootfs, buildSetPasswordScript("root", password), onLog)
            rootSet = rootRc == 0
            if (rootSet) {
                manager.getContainer(containerId)?.let {
                    manager.updateContainer(it.copy(rootPasswordSet = password.isNotEmpty()))
                }
            }
        } else if (target == "root") {
            // Direct root password change — keep the config flag in sync too.
            manager.getContainer(containerId)?.let {
                manager.updateContainer(it.copy(rootPasswordSet = password.isNotEmpty()))
            }
        }
        onLog("✓ Password ${if (password.isEmpty()) "cleared" else "updated"} for '$target'")
        return AccountResult(true, "Password ${if (password.isEmpty()) "cleared" else "updated"} for '$target'" +
            if (alsoSetRoot && target != "root") {
                if (rootSet) " (root updated too)" else " (root update failed)"
            } else {
                ""
            })
    }

    /** Change the default session account (must already exist in the guest). */
    fun changeDefaultUser(
        context: Context,
        containerId: String,
        name: String,
        onLog: (String) -> Unit = {}
    ): AccountResult {
        val user = name.trim().lowercase()
        val manager = ContainerManager(context)
        val config = manager.getContainer(containerId) ?: return AccountResult(false, "Container not found")
        val rootfs = File(manager.getContainerRootfsPath(containerId))
        if (user == "root" && identityModeFor(config) != ContainerConfig.IDENTITY_MODE_ROOT) {
            return AccountResult(false, "Root default requires 'Root' mode")
        }
        if (user != "root" && listUsers(rootfs).none { it.name == user && it.uid >= 1000 }) {
            return AccountResult(false, "User '$user' does not exist in the guest")
        }
        manager.updateContainer(
            config.copy(
                defaultUser = if (user == "root") null else user,
                username = user,
                accountProvisioned = if (user == "root") config.accountProvisioned else true
            )
        )
        // Keep /etc/openvm/username in sync (read by legacy identity scripts).
        try {
            File(rootfs, "etc/openvm").mkdirs()
            File(rootfs, "etc/openvm/username").writeText("$user\n")
        } catch (e: Exception) {
            Log.w(TAG, "write username file: ${e.message}")
        }
        onLog("✓ Default user set to '$user'")
        return AccountResult(true, "Default user set to '$user'")
    }

    /**
     * Switch privilege mode. Persisted on the config; the per-mode filesystem
     * side effects are applied immediately:
     *  - root       : restore legacy uid0 display alias via applySessionIdentity.
     *  - sudoer     : drop the alias, ensure real account + sudo shim v2.
     *  - restricted : drop the alias, ensure real account, REMOVE sudo shims.
     */
    fun changeIdentityMode(
        context: Context,
        containerId: String,
        mode: String,
        onLog: (String) -> Unit = {}
    ): AccountResult {
        val normalized = when (mode.trim().lowercase()) {
            ContainerConfig.IDENTITY_MODE_ROOT -> ContainerConfig.IDENTITY_MODE_ROOT
            ContainerConfig.IDENTITY_MODE_RESTRICTED -> ContainerConfig.IDENTITY_MODE_RESTRICTED
            ContainerConfig.IDENTITY_MODE_SUDOER -> ContainerConfig.IDENTITY_MODE_SUDOER
            else -> return AccountResult(false, "Unknown mode '$mode'")
        }
        val manager = ContainerManager(context)
        val config = manager.getContainer(containerId) ?: return AccountResult(false, "Container not found")
        val rootfs = File(manager.getContainerRootfsPath(containerId))
        val engine = ContainerRestoreEngine(context)

        if (normalized != ContainerConfig.IDENTITY_MODE_ROOT) {
            // sudoer/restricted need the real account; provision on demand.
            val provisioned = engine.provisionGuestAccounts(rootfs, onLog = onLog)
            if (!provisioned) {
                return AccountResult(
                    false,
                    "Could not provision the guest account — cannot switch to '$normalized'"
                )
            }
        }
        val userTypeForMode = ContainerConfig.userTypeForIdentityMode(normalized)
        manager.updateContainer(
            manager.getContainer(containerId)?.copy(userType = userTypeForMode)
                ?: config.copy(userType = userTypeForMode)
        )

        // Filesystem side effects per mode.
        if (normalized == ContainerConfig.IDENTITY_MODE_RESTRICTED) {
            engine.removeSudoShims(rootfs, onLog)
            engine.restorePasswdRootIdentity(rootfs) // no uid0 alias while uid 1000
        } else {
            // ensure shim v2 present for root/sudoer (no-op in restricted)
            engine.installSudoShim(rootfs, onLog)
            if (normalized == ContainerConfig.IDENTITY_MODE_ROOT) {
                val current = manager.getContainer(containerId)
                engine.applySessionIdentity(
                    rootfs,
                    current?.username?.takeIf { it.isNotBlank() } ?: DEFAULT_GUEST_USER,
                    onLog,
                    ContainerConfig.IDENTITY_MODE_ROOT
                )
            } else {
                // sudoer: a uid0 alias for the session user (even an unmanaged
                // one from older builds) would make `su -l <user>` silently stay
                // root — strip it so the credential drop actually happens.
                val sessionUser = manager.getContainer(containerId)?.defaultUser
                    ?.takeIf { it.isNotBlank() }
                    ?: config.defaultUser?.takeIf { it.isNotBlank() }
                    ?: config.username.takeIf { it.isNotBlank() }
                engine.restorePasswdRootIdentity(rootfs, sessionUser)
            }
        }
        onLog("✓ Identity mode set to '$normalized' (applies to new sessions)")
        return AccountResult(true, "Mode '$normalized' — applies to new sessions")
    }

    /** Add [user] to [group] (group must exist; idempotent). */
    fun addGroup(
        context: Context,
        containerId: String,
        user: String,
        group: String,
        onLog: (String) -> Unit = {}
    ): AccountResult {
        val rootfs = File(ContainerManager(context).getContainerRootfsPath(containerId))
        val rc = runGuestRoot(context, rootfs, buildGroupScript(user.trim(), group.trim(), add = true), onLog)
        return if (rc == 0) {
            AccountResult(true, "Added '$user' to '$group'")
        } else {
            AccountResult(false, "Could not add '$user' to '$group' (exit $rc)")
        }
    }

    /** Remove [user] from [group] (idempotent). */
    fun removeGroup(
        context: Context,
        containerId: String,
        user: String,
        group: String,
        onLog: (String) -> Unit = {}
    ): AccountResult {
        val rootfs = File(ContainerManager(context).getContainerRootfsPath(containerId))
        val rc = runGuestRoot(context, rootfs, buildGroupScript(user.trim(), group.trim(), add = false), onLog)
        return if (rc == 0) {
            AccountResult(true, "Removed '$user' from '$group'")
        } else {
            AccountResult(false, "Could not remove '$user' from '$group' (exit $rc)")
        }
    }

    // ── Internal helpers ─────────────────────────────────────────────────────

    /** Resolve a guest login shell: explicit [shell] → /bin/bash → /bin/sh. */
    fun resolveShell(rootfs: File, shell: String?): String {
        shell?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        listOf("bin/bash", "usr/bin/bash", "bin/sh", "usr/bin/sh").forEach { rel ->
            val f = File(rootfs, rel)
            if (f.isFile || java.nio.file.Files.exists(f.toPath())) return "/$rel"
        }
        return "/bin/sh"
    }
}
