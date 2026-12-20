package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * GuestAccountManager builds POSIX shell scripts that are executed as the
 * (emulated-root) guest via ProotRunner. Everything user-controlled (account
 * name, password, hostname, group names) must be single-quoted through
 * [GuestAccountManager.shellQuote] so quotes / `$` / `;` in a password can
 * never escape the generated line.
 */
class GuestAccountManagerScriptTest {

    private fun assertShellParses(script: String, label: String) {
        val dir = createTempDirectory("openvm-acct").toFile()
        try {
            val out = File(dir, "$label.sh")
            out.writeText(script)
            for (shell in listOf("sh", "bash")) {
                val p = ProcessBuilder(shell, "-n", out.absolutePath)
                    .redirectErrorStream(true)
                    .start()
                val err = p.inputStream.bufferedReader().readText()
                val code = p.waitFor()
                assertEquals("$shell -n failed for $label:\n$err", 0, code)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    // ── shellQuote ────────────────────────────────────────────────────────

    @Test
    fun shellQuoteWrapsInSingleQuotesAndEscapesEmbeddedQuotes() {
        assertEquals("'openvm'", GuestAccountManager.shellQuote("openvm"))
        assertEquals("''", GuestAccountManager.shellQuote(""))
        // POSIX-safe re-opening of the quote around a single quote.
        assertEquals("'it'\\''s'", GuestAccountManager.shellQuote("it's"))
        assertEquals("'a\"b'", GuestAccountManager.shellQuote("a\"b"))
        assertEquals("'\$HOME'", GuestAccountManager.shellQuote("\$HOME"))
        assertEquals("'a;b|c&d'", GuestAccountManager.shellQuote("a;b|c&d"))
    }

    // ── create user ───────────────────────────────────────────────────────

    @Test
    fun createUserScriptQuotesIdentityAndAllocatesRealUid() {
        val script = GuestAccountManager.buildCreateUserScript("openvm", "/bin/bash")
        assertShellParses(script, "create-user")
        assertTrue(script.contains("u='openvm'"))
        assertTrue(script.contains("sh='/bin/bash'"))
        // uid allocation: first free uid >= 1000, bounded probe window.
        assertTrue(script.contains("c=1000"))
        assertTrue(script.contains("-le 1010"))
        // Idempotency + tool fallback chain.
        assertTrue(script.contains("OK_USER_EXISTS"))
        assertTrue(script.contains("command -v useradd"))
        assertTrue(script.contains("busybox adduser -D"))
        // Supplemental groups only added when they exist in /etc/group.
        assertTrue(script.contains("for g in wheel users audio video"))
        // Home fallback when useradd could not create it.
        assertTrue(script.contains("cp -a /etc/skel/."))
    }

    @Test
    fun createUserScriptSurvivesHostileAccountName() {
        // Direct callers validate names, but the script itself must stay
        // parseable and quote-safe even for garbage input.
        val hostile = "x'; useradd pwn; echo '"
        val script = GuestAccountManager.buildCreateUserScript(hostile, "/bin/sh'; reboot")
        assertShellParses(script, "create-user-hostile")
        assertTrue(
            "account must be single-quoted",
            script.contains("u=" + GuestAccountManager.shellQuote(hostile))
        )
        assertTrue(
            "shell must be single-quoted",
            script.contains("sh=" + GuestAccountManager.shellQuote("/bin/sh'; reboot"))
        )
        // The raw unquoted payload must not appear.
        assertFalse(script.contains("u=x'"))
    }

    // ── set password ──────────────────────────────────────────────────────

    @Test
    fun setPasswordScriptPipesThroughChpasswdNeverInterpolatesRaw() {
        val password = "pa\$\$'w0rd\"; rm -rf / #"
        val script = GuestAccountManager.buildSetPasswordScript("openvm", password)
        assertShellParses(script, "set-password")
        // Password only ever enters the script as a single-quoted literal…
        assertTrue(
            script.contains("pw=" + GuestAccountManager.shellQuote(password))
        )
        // …and is consumed via chpasswd stdin, not string interpolation.
        assertTrue(script.contains("printf '%s:%s\\n' \"\$u\" \"\$pw\" | chpasswd"))
        // Manual-hash fallbacks for distros without chpasswd.
        assertTrue(script.contains("cryptpw -m sha512"))
        assertTrue(script.contains("openssl passwd -6"))
        assertTrue(script.contains("OK_PASSWORD_SET"))
    }

    @Test
    fun setPasswordScriptClearsPasswordWhenEmpty() {
        val script = GuestAccountManager.buildSetPasswordScript("openvm", "")
        assertShellParses(script, "set-password-empty")
        assertTrue(script.contains("pw=''"))
        assertTrue(script.contains("passwd -d"))
        assertTrue(script.contains("OK_PASSWORD_CLEARED"))
    }

    @Test
    fun setPasswordScriptQuotesUserForShadowEdits() {
        val script = GuestAccountManager.buildSetPasswordScript("openvm", "hunter2")
        // sed edits are anchored to the quoted user variable.
        assertTrue(script.contains("s|^\$u:[^:]*:|\$u::|") || script.contains("passwd -d \"\$u\""))
        assertTrue(script.contains("u='openvm'"))
    }

    // ── delete user ───────────────────────────────────────────────────────

    @Test
    fun deleteUserScriptRefusesRootAndHonorsRemoveHome() {
        // Both branches ship in the script; the runtime rmhome flag selects one.
        val keepHome = GuestAccountManager.buildDeleteUserScript("alice", removeHome = false)
        assertShellParses(keepHome, "delete-user-keep")
        assertTrue(keepHome.contains("DELETE_USER_REFUSED uid0"))
        assertTrue(keepHome.contains("rmhome=0"))
        assertTrue(keepHome.contains("chmod 700 \"\$home\""))
        assertTrue(keepHome.contains("userdel \"\$u\""))

        val removeHome = GuestAccountManager.buildDeleteUserScript("alice", removeHome = true)
        assertShellParses(removeHome, "delete-user-rm")
        assertTrue(removeHome.contains("rmhome=1"))
        assertTrue(removeHome.contains("userdel -r \"\$u\""))
        assertTrue(removeHome.contains("OK_USER_DELETED"))
    }

    // ── groups + hostname ─────────────────────────────────────────────────

    @Test
    fun groupScriptUsesGpasswdWithFallback() {
        val add = GuestAccountManager.buildGroupScript("alice", "audio", add = true)
        assertShellParses(add, "group-add")
        assertTrue(add.contains("gpasswd -a \"\$u\" \"\$g\""))
        // Result line reports the runtime action variable.
        assertTrue(add.contains("OK_GROUP_\$action"))

        val remove = GuestAccountManager.buildGroupScript("alice", "audio", add = false)
        assertShellParses(remove, "group-remove")
        assertTrue(remove.contains("gpasswd -d \"\$u\" \"\$g\""))
    }

    @Test
    fun setHostnameScriptQuotesTheName() {
        val script = GuestAccountManager.buildSetHostnameScript("openvm-lab")
        assertShellParses(script, "set-hostname")
        assertTrue(script.contains("h='openvm-lab'"))
        assertTrue(script.contains("echo \"\$h\" > /etc/hostname"))
        assertTrue(script.contains("127.0.1.1"))
        assertTrue(script.contains("OK_HOSTNAME"))
    }

    // ── validation rules ──────────────────────────────────────────────────

    @Test
    fun acceptableUsernamesFollowPosixRulesAndReserveSystemNames() {
        assertTrue(GuestAccountManager.isAcceptableUsername("openvm"))
        assertTrue(GuestAccountManager.isAcceptableUsername("a"))
        assertTrue(GuestAccountManager.isAcceptableUsername("_build"))
        assertTrue(GuestAccountManager.isAcceptableUsername("dev-01_x"))
        assertFalse(GuestAccountManager.isAcceptableUsername("root"))
        assertFalse(GuestAccountManager.isAcceptableUsername("sshd"))
        assertFalse(GuestAccountManager.isAcceptableUsername("nobody"))
        assertFalse(GuestAccountManager.isAcceptableUsername("1abc"))
        assertFalse(GuestAccountManager.isAcceptableUsername("-abc"))
        // Mixed case is NORMALIZED, not rejected: every caller (createUser,
        // provisioning, the AddUser dialog) lowercases before the name reaches
        // a passwd file, so "Upper" is created as "upper".
        assertTrue(GuestAccountManager.isAcceptableUsername("Upper"))
        assertFalse(GuestAccountManager.isAcceptableUsername("with space"))
        assertFalse(GuestAccountManager.isAcceptableUsername("with:colon"))
        assertFalse(GuestAccountManager.isAcceptableUsername("a".repeat(33)))
        assertTrue(GuestAccountManager.isAcceptableUsername("a".repeat(32)))
    }

    @Test
    fun acceptablePasswordsRejectTransportBreakersOnly() {
        assertTrue(GuestAccountManager.isAcceptablePassword(""))
        assertTrue(GuestAccountManager.isAcceptablePassword("hunter2"))
        assertTrue(GuestAccountManager.isAcceptablePassword("pa\$\$w0rd'\"; ok"))
        assertTrue(GuestAccountManager.isAcceptablePassword("üñïçødé"))
        // Colons break chpasswd's user:password line, newlines break transport.
        assertFalse(GuestAccountManager.isAcceptablePassword("a:b"))
        assertFalse(GuestAccountManager.isAcceptablePassword("a\nb"))
        assertFalse(GuestAccountManager.isAcceptablePassword("a\rb"))
        assertFalse(GuestAccountManager.isAcceptablePassword("a\u0000b"))
        assertFalse(GuestAccountManager.isAcceptablePassword("x".repeat(129)))
        assertTrue(GuestAccountManager.isAcceptablePassword("x".repeat(128)))
    }

    @Test
    fun acceptableHostnameIsRfc1123AndNotLocalhost() {
        assertTrue(GuestAccountManager.isAcceptableHostname("openvm"))
        assertTrue(GuestAccountManager.isAcceptableHostname("openvm-1"))
        assertTrue(GuestAccountManager.isAcceptableHostname("a1-b2.c3"))
        assertFalse(GuestAccountManager.isAcceptableHostname("localhost"))
        assertFalse(GuestAccountManager.isAcceptableHostname("-openvm"))
        assertFalse(GuestAccountManager.isAcceptableHostname("openvm-"))
        assertFalse(GuestAccountManager.isAcceptableHostname("open vm"))
        assertFalse(GuestAccountManager.isAcceptableHostname("a".repeat(64)))
        assertTrue(GuestAccountManager.isAcceptableHostname("a".repeat(63)))
    }

    // ── passwd / shadow parsing (pure file reads) ─────────────────────────

    private fun rootfsWith(content: String, path: String = "etc/passwd"): File {
        val root = createTempDirectory("openvm-passwd").toFile()
        val f = File(root, path)
        f.parentFile!!.mkdirs()
        f.writeText(content)
        return root
    }

    @Test
    fun hasRealUidUserRequiresUidAtLeast1000() {
        val root = rootfsWith(
            "root:x:0:0:root:/root:/bin/bash\n" +
                "sync:x:4:65534:sync:/bin:/bin/sync\n" +
                "openvm:x:1000:1000:OpenVM:/home/openvm:/bin/bash\n"
        )
        try {
            assertTrue(GuestAccountManager.hasRealUidUser(root, "openvm"))
            assertFalse(GuestAccountManager.hasRealUidUser(root, "root"))
            assertFalse(GuestAccountManager.hasRealUidUser(root, "sync"))
            assertFalse(GuestAccountManager.hasRealUidUser(root, "ghost"))
            assertFalse(GuestAccountManager.hasRealUidUser(root, ""))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun listUsersReturnsRootAndRealUsersWithGroups() {
        val root = createTempDirectory("openvm-listusers").toFile()
        try {
            File(root, "etc").mkdirs()
            File(root, "etc/passwd").writeText(
                listOf(
                    "root:x:0:0:root:/root:/bin/bash",
                    "sync:x:4:65534:sync:/bin:/bin/sync",
                    "openvm:x:1000:1000:OpenVM:/home/openvm:/bin/bash",
                    "alice:x:1001:1001::/home/alice:/bin/zsh",
                    "nobody:x:65534:65534:nobody:/nonexistent:/usr/sbin/nologin",
                    "nixbld1:x:30001:30000:Nix build:/var/empty:/sbin/nologin"
                ).joinToString("\n")
            )
            File(root, "etc/group").writeText(
                listOf(
                    "sudo:x:27:openvm,alice",
                    "audio:x:29:openvm"
                ).joinToString("\n")
            )
            val users = GuestAccountManager.listUsers(root)
            assertEquals(
                listOf("root", "alice", "openvm"),
                users.map { it.name }
            )
            val openvm = users.first { it.name == "openvm" }
            assertEquals(1000, openvm.uid)
            assertEquals(1000, openvm.gid)
            assertEquals("/home/openvm", openvm.home)
            assertEquals("/bin/bash", openvm.shell)
            assertEquals(listOf("audio", "sudo"), openvm.groups)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rootPasswordStateClassifiesShadowEntries() {
        val cases = mapOf(
            "root:\$6\$salt\$hash:19700:0:99999:7:::" to "set",
            "root::19700:0:99999:7:::" to "empty",
            "root:!:19700:0:99999:7:::" to "locked",
            "root:*:19700:0:99999:7:::" to "locked",
            "daemon:*:19700:0:99999:7:::" to "missing"
        )
        for ((shadow, expected) in cases) {
            val root = rootfsWith(shadow, path = "etc/shadow")
            try {
                assertEquals(expected, GuestAccountManager.rootPasswordState(root))
            } finally {
                root.deleteRecursively()
            }
        }
        val noShadow = createTempDirectory("openvm-noshadow").toFile()
        try {
            assertEquals("missing", GuestAccountManager.rootPasswordState(noShadow))
        } finally {
            noShadow.deleteRecursively()
        }
    }

    // ── identity-mode resolution (pure) ───────────────────────────────────

    @Test
    fun identityModeForNormalizesUnknownModesToSudoer() {
        fun config(userType: String?) = userType?.let {
            ContainerConfig(
                id = "c1", distro = "debian", de = "xfce4", wm = "none",
                name = "Test", username = "openvm", software = emptyList(),
                createdAt = 0L, isInstalled = true, userType = it
            )
        }
        assertEquals(
            ContainerConfig.IDENTITY_MODE_ROOT,
            GuestAccountManager.identityModeFor(config(ContainerConfig.USER_TYPE_ROOT))
        )
        assertEquals(
            ContainerConfig.IDENTITY_MODE_RESTRICTED,
            GuestAccountManager.identityModeFor(config(ContainerConfig.USER_TYPE_USER))
        )
        assertEquals(
            ContainerConfig.IDENTITY_MODE_SUDOER,
            GuestAccountManager.identityModeFor(config(ContainerConfig.USER_TYPE_SUDO))
        )
        assertEquals(
            ContainerConfig.IDENTITY_MODE_SUDOER,
            GuestAccountManager.identityModeFor(config("admin"))
        )
        assertEquals(
            ContainerConfig.IDENTITY_MODE_SUDOER,
            GuestAccountManager.identityModeFor(null)
        )
    }

    @Test
    fun provisionMarkerPathIsStableForRestoredBackups() {
        // The marker lives INSIDE the rootfs (survives backup/restore round
        // trips) — its path is a cross-build contract.
        assertEquals("var/lib/openvm/account_provisioned_v1", GuestAccountManager.PROVISION_MARKER)
        assertEquals("openvm", GuestAccountManager.DEFAULT_GUEST_USER)
    }

    @Test
    fun resolveShellPrefersExplicitThenBashThenSh() {
        val withBash = createTempDirectory("openvm-shell-bash").toFile()
        try {
            File(withBash, "bin").mkdirs()
            File(withBash, "bin/bash").writeText("")
            assertEquals("/bin/zsh", GuestAccountManager.resolveShell(withBash, "/bin/zsh"))
            assertEquals("/bin/bash", GuestAccountManager.resolveShell(withBash, null))
            // Blank explicit shell falls back to probing.
            assertEquals("/bin/bash", GuestAccountManager.resolveShell(withBash, " "))
        } finally {
            withBash.deleteRecursively()
        }
        val bare = createTempDirectory("openvm-shell-bare").toFile()
        try {
            assertEquals("/bin/sh", GuestAccountManager.resolveShell(bare, null))
        } finally {
            bare.deleteRecursively()
        }
    }
}
