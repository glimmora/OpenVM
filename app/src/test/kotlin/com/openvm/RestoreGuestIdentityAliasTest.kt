package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Session-identity file surgery on the guest rootfs ([RestoreGuestIdentity]):
 * the passwd uid0 alias round-trip, username detection, and the
 * sudoer/restricted requirement that a uid0 alias for the real account must
 * NEVER survive (otherwise `su -l <user>` silently stays root).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RestoreGuestIdentityAliasTest {

    private fun newRootfs(): File = createTempDirectory("openvm-identity").toFile()

    private fun write(rootfs: File, path: String, content: String): File {
        val f = File(rootfs, path)
        f.parentFile?.mkdirs()
        f.writeText(content)
        return f
    }

    private fun read(rootfs: File, path: String): String? {
        val f = File(rootfs, path)
        return if (f.isFile) f.readText() else null
    }

    private fun engine(): ContainerRestoreEngine = ContainerRestoreEngine(RuntimeEnvironment.getApplication())

    private fun basePasswd(): String = listOf(
        "root:x:0:0:root:/root:/bin/bash",
        "daemon:x:2:2:daemon:/sbin:/sbin/nologin",
        "openvm:x:1000:1000::/home/openvm:/bin/bash"
    ).joinToString("\n") + "\n"

    // ── uid0 alias install / restore round-trip ───────────────────────────

    @Test
    fun installPasswdUid0AliasPutsGuestFirstAndKeepsRoot() {
        val rootfs = newRootfs()
        try {
            write(rootfs, "etc/passwd", basePasswd())
            engine().installPasswdUid0Alias(rootfs, "openvm", "/home/openvm")
            val lines = read(rootfs, "etc/passwd")!!.lines().filter { it.isNotBlank() }
            assertEquals("# openvm-uid0-alias", lines[0])
            assertEquals("openvm:x:0:0:openvm:/home/openvm:/bin/bash", lines[1])
            // Real root line survives (getpwnam("root") must resolve).
            assertTrue(lines.any { it == "root:x:0:0:root:/root:/bin/bash" })
            // Real uid 1000 line survives (filesystem ownership consistency).
            assertTrue(lines.any { it == "openvm:x:1000:1000::/home/openvm:/bin/bash" })
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun installPasswdUid0AliasIsIdempotentAndDropsStaleAlias() {
        val rootfs = newRootfs()
        try {
            write(
                rootfs, "etc/passwd",
                "# openvm-uid0-alias\n" +
                    "olduser:x:0:0:olduser:/home/olduser:/bin/bash\n" +
                    basePasswd() +
                    "unmanaged:x:0:0:unmanaged:/home/unmanaged:/bin/bash\n"
            )
            engine().installPasswdUid0Alias(rootfs, "openvm", "/home/openvm")
            engine().installPasswdUid0Alias(rootfs, "openvm", "/home/openvm")
            val text = read(rootfs, "etc/passwd")!!
            // Exactly one managed alias block, for the current session user.
            assertEquals(1, Regex("^# openvm-uid0-alias$", RegexOption.MULTILINE).findAll(text).count())
            assertEquals(1, Regex("^openvm:x:0:0:", RegexOption.MULTILINE).findAll(text).count())
            // The previous session user's alias is replaced, not stacked.
            assertFalse(text.contains("olduser:x:0:0"))
            // Unrelated uid0 accounts (e.g. toor) are never touched.
            assertTrue(text.contains("unmanaged:x:0:0"))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun restorePasswdRootIdentityRemovesManagedAndUnmanagedAliases() {
        val rootfs = newRootfs()
        try {
            write(
                rootfs, "etc/passwd",
                "# openvm-uid0-alias\n" +
                    "openvm:x:0:0:openvm:/home/openvm:/bin/bash\n" +
                    basePasswd()
            )
            engine().restorePasswdRootIdentity(rootfs, "openvm")
            val text = read(rootfs, "etc/passwd")!!
            assertFalse(text.contains("openvm:x:0:0"))
            assertFalse(text.contains("# openvm-uid0-alias"))
            assertTrue(text.contains("openvm:x:1000:1000"))
            assertTrue(text.contains("root:x:0:0:root:/root:/bin/bash"))

            // Without a user, only managed blocks are removed.
            write(
                rootfs, "etc/passwd",
                "# openvm-uid0-alias\n" +
                    "openvm:x:0:0:openvm:/home/openvm:/bin/bash\n" +
                    basePasswd()
            )
            engine().restorePasswdRootIdentity(rootfs)
            val text2 = read(rootfs, "etc/passwd")!!
            assertFalse(text2.contains("# openvm-uid0-alias"))
            assertTrue(text2.contains("root:x:0:0:root:/root:/bin/bash"))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun restorePasswdRootIdentityOnlyStripsAliasesForTheNamedUser() {
        val rootfs = newRootfs()
        try {
            write(
                rootfs, "etc/passwd",
                "root:x:0:0:root:/root:/bin/bash\n" +
                    "toor:x:0:0:toor:/root:/bin/sh\n" +
                    "openvm:x:1000:1000::/home/openvm:/bin/bash\n" +
                    "alice:x:0:0:alice:/home/alice:/bin/bash\n"
            )
            engine().restorePasswdRootIdentity(rootfs, "openvm")
            val text = read(rootfs, "etc/passwd")!!
            assertFalse(text.contains("openvm:x:0:0"))
            // Other names' uid0 entries are system accounts — untouched.
            assertTrue(text.contains("toor:x:0:0"))
            assertTrue(text.contains("alice:x:0:0"))
            assertTrue(text.contains("openvm:x:1000:1000"))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun restorePasswdRootIdentityHandlesMissingPasswdAndFinalNewline() {
        val rootfs = newRootfs()
        try {
            // No /etc/passwd: no-op, no crash.
            engine().restorePasswdRootIdentity(rootfs, "openvm")
            assertNull(read(rootfs, "etc/passwd"))

            // Passwd without trailing newline must not corrupt the last entry.
            write(rootfs, "etc/passwd", basePasswd().trimEnd())
            engine().restorePasswdRootIdentity(rootfs, "openvm")
            val text = read(rootfs, "etc/passwd")!!
            assertTrue(text.endsWith("\n"))
            assertTrue(text.contains("openvm:x:1000:1000::/home/openvm:/bin/bash"))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    // ── username / uid detection ──────────────────────────────────────────

    @Test
    fun detectGuestUsernamePrefersOpenVMHomeThenAlphabeticalThenPasswd() {
        val rootfs = newRootfs()
        try {
            // 1) /home scan, OpenVM wins case-insensitively over alphabetical first.
            for (dir in listOf(".hidden", "zeta", "OpenVM")) File(rootfs, "home/$dir").mkdirs()
            assertEquals("OpenVM", engine().detectGuestUsername(rootfs))

            // 2) Hidden dirs skipped; first alphabetical home wins.
            val rootfs2 = newRootfs()
            try {
                for (dir in listOf(".cache", "bob", "alice")) File(rootfs2, "home/$dir").mkdirs()
                assertEquals("alice", engine().detectGuestUsername(rootfs2))
            } finally {
                rootfs2.deleteRecursively()
            }
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun detectGuestUsernameFallsBackToLowestRealUidInPasswd() {
        val rootfs = newRootfs()
        try {
            write(
                rootfs, "etc/passwd",
                "root:x:0:0:root:/root:/bin/bash\n" +
                    "u1:x:1001:1001::/home/u1:/bin/bash\n" +
                    "u0:x:1000:1000::/home/u0:/bin/bash\n" +
                    "nobody:x:65534:65534:nobody:/nonexistent:/usr/sbin/nologin\n" +
                    "nixbld1:x:30001:30000:Nix build:/var/empty:/sbin/nologin\n"
            )
            assertEquals("u0", engine().detectGuestUsername(rootfs))

            // Only root present → null.
            val rootfs2 = newRootfs()
            try {
                write(rootfs2, "etc/passwd", "root:x:0:0:root:/root:/bin/bash\n")
                assertNull(engine().detectGuestUsername(rootfs2))
            } finally {
                rootfs2.deleteRecursively()
            }
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun detectGuestUidGidPrefersRealUidOverUid0Alias() {
        val rootfs = newRootfs()
        try {
            write(
                rootfs, "etc/passwd",
                "openvm:x:0:0:openvm:/home/openvm:/bin/bash\n" +
                    basePasswd()
            )
            assertEquals(1000 to 1000, engine().detectGuestUidGid(rootfs, "openvm"))
            assertEquals(0 to 0, engine().detectGuestUidGid(rootfs, "root"))
            // Unknown user / missing passwd → sane defaults, never a crash.
            assertEquals(1000 to 1000, engine().detectGuestUidGid(rootfs, "ghost"))

            val bare = newRootfs()
            try {
                assertEquals(1000 to 1000, engine().detectGuestUidGid(bare, "anyone"))
            } finally {
                bare.deleteRecursively()
            }
        } finally {
            rootfs.deleteRecursively()
        }
    }

    // ── applySessionIdentity per mode ─────────────────────────────────────

    @Test
    fun applySessionIdentityRootWritesMarkerAndStripsAlias() {
        val rootfs = newRootfs()
        try {
            write(
                rootfs, "etc/passwd",
                "# openvm-uid0-alias\n" +
                    "openvm:x:0:0:openvm:/home/openvm:/bin/bash\n" +
                    basePasswd()
            )
            engine().applySessionIdentity(rootfs, "root", identityMode = ContainerConfig.IDENTITY_MODE_ROOT)
            assertEquals("root\n", read(rootfs, "etc/openvm/username"))
            assertFalse(read(rootfs, "etc/passwd")!!.contains("openvm:x:0:0"))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun applySessionIdentitySudoerNeverLeavesAUid0AliasForTheSessionUser() {
        val rootfs = newRootfs()
        try {
            write(
                rootfs, "etc/passwd",
                "# openvm-uid0-alias\n" +
                    "openvm:x:0:0:openvm:/home/openvm:/bin/bash\n" +
                    basePasswd()
            )
            // Provisioning marker present → fast path, no guest exec needed.
            write(rootfs, "var/lib/openvm/account_provisioned_v1", "user=openvm\n")
            write(
                rootfs, "etc/nsswitch.conf",
                "passwd:         files systemd\ngroup:          files systemd\n"
            )
            engine().applySessionIdentity(
                rootfs, "openvm",
                identityMode = ContainerConfig.IDENTITY_MODE_SUDOER
            )
            val passwd = read(rootfs, "etc/passwd")!!
            // Requirement: no uid0 alias in sudoer/restricted mode, or
            // `su -l <user>` silently stays root.
            assertFalse("uid0 alias must be stripped in sudoer mode", passwd.contains("openvm:x:0:0"))
            assertTrue(passwd.contains("root:x:0:0:root:/root:/bin/bash"))
            assertTrue(passwd.contains("openvm:x:1000:1000"))
            assertEquals("openvm\n", read(rootfs, "etc/openvm/username"))
            // System-wide identity exports exist (USER/HOME for GUI shells).
            val identity = read(rootfs, "etc/profile.d/openvm-identity.sh")
            assertTrue(identity != null && identity.contains("OPENVM_USERNAME"))
            // nsswitch prefers files so systemd nss cannot remap the real uid.
            val nss = read(rootfs, "etc/nsswitch.conf")
            if (nss != null) {
                assertTrue(nss.contains("passwd:         files"))
            }
            // whoami/id wrappers are intentionally NOT installed here.
            assertFalse(File(rootfs, "usr/local/bin/whoami").exists())
        } finally {
            rootfs.deleteRecursively()
        }
    }

    // ── provisioning failure policy ───────────────────────────────────────

    @Test
    fun provisionGuestAccountsStopsPermanentlyOnUnsupportedMarker() {
        val rootfs = newRootfs()
        try {
            write(rootfs, "etc/passwd", basePasswd())
            write(rootfs, "var/lib/openvm/account_provisioned_unsupported", "attempts=3\n")
            val logs = mutableListOf<String>()
            val ok = engine().provisionGuestAccounts(rootfs, onLog = { logs.add(it) })
            assertFalse(ok)
            assertTrue(logs.any { it.contains("unsupported") })
            // No side effects, no attempt counter churn.
            assertNull(read(rootfs, "var/lib/openvm/account_provision_attempts"))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun provisionGuestAccountsTreatsMissingPasswdAsStillInstalling() {
        val rootfs = newRootfs()
        try {
            val ok = engine().provisionGuestAccounts(rootfs, onLog = {})
            assertFalse(ok)
            // "Possibly still installing" is never counted as a failure.
            assertNull(read(rootfs, "var/lib/openvm/account_provision_attempts"))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    // ── identity / prompt scripts ─────────────────────────────────────────

    @Test
    fun applySessionIdentitySanitizesHostileDetectedUsername() {
        // The username can originate from an image-baked /home directory scan
        // or a restored backup's config JSON. It is interpolated into
        // root-sourced profile.d scripts, the Alpine PS1 patch, the passwd
        // uid0 alias line and /etc/openvm/username — quotes/$/semicolons must
        // never survive into any of them.
        val rootfs = newRootfs()
        try {
            write(rootfs, "etc/passwd", basePasswd())
            // Provisioning marker → fast path, no guest exec needed.
            write(rootfs, "var/lib/openvm/account_provisioned_v1", "user=openvm\n")
            val evil = "O\"VM'; reboot #"
            engine().applySessionIdentity(rootfs, evil, identityMode = ContainerConfig.IDENTITY_MODE_ROOT)

            val identity = read(rootfs, "etc/profile.d/openvm-identity.sh")!!
            val prompt = read(rootfs, "etc/profile.d/zz-openvm-prompt.sh")!!
            val passwd = read(rootfs, "etc/passwd")!!
            val usernameFile = read(rootfs, "etc/openvm/username")!!
            // The scripts legitimately contain their own single quotes
            // (tr -d '[:space:]'), so the invariant checked here is: the raw
            // payload is gone and every artifact referencing the user carries
            // only the sanitized inert name ("OVMreboot" — quotes/;$/# gone).
            for (artifact in listOf(identity, prompt, passwd, usernameFile)) {
                assertFalse("raw payload survived: $artifact", artifact.contains(evil))
                assertFalse(artifact.contains("reboot #"))
                assertFalse(artifact.contains("; reboot"))
            }
            assertFalse("passwd must stay quote-free", passwd.contains("'") || passwd.contains("\""))
            assertFalse(
                "username file must stay quote-free",
                usernameFile.contains("'") || usernameFile.contains("\"")
            )
            // Only the sanitized name remains, everywhere it is referenced.
            assertEquals("OVMreboot\n", usernameFile)
            assertTrue(identity.contains("OPENVM_USERNAME=\"OVMreboot\""))
            val lines = passwd.lines().filter { it.isNotBlank() }
            assertEquals("# openvm-uid0-alias", lines[0])
            assertEquals("OVMreboot:x:0:0:OVMreboot:/home/OVMreboot:/bin/bash", lines[1])
            // The alias line stays a single well-formed passwd entry (a colon
            // or newline in the raw name used to corrupt /etc/passwd).
            assertTrue(Regex("^OVMreboot:x:0:0:OVMreboot:/home/OVMreboot:/bin/bash$").matches(lines[1]))
            // Generated scripts still parse as standalone sh.
            for ((name, script) in listOf("identity" to identity, "prompt" to prompt)) {
                val dir = createTempDirectory("openvm-evil-$name").toFile()
                try {
                    val f = File(dir, "$name.sh")
                    f.writeText(script)
                    assertEquals(0, ProcessBuilder("sh", "-n", f.absolutePath).start().waitFor())
                } finally {
                    dir.deleteRecursively()
                }
            }

            // A fully hostile name falls back to the safe default.
            val rootfs2 = newRootfs()
            try {
                write(rootfs2, "etc/passwd", basePasswd())
                write(rootfs2, "var/lib/openvm/account_provisioned_v1", "user=openvm\n")
                engine().applySessionIdentity(
                    rootfs2, "\"'`\$;",
                    identityMode = ContainerConfig.IDENTITY_MODE_ROOT
                )
                assertEquals("OpenVM\n", read(rootfs2, "etc/openvm/username"))
                assertTrue(read(rootfs2, "etc/passwd")!!.contains("OpenVM:x:0:0:OpenVM:/home/OpenVM:/bin/bash"))
            } finally {
                rootfs2.deleteRecursively()
            }
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun identityScriptExportsUserAndHomeWithoutRootFallback() {
        val script = buildOpenVMIdentityScript("OpenVM")
        assertTrue(script.contains("OPENVM_USERNAME=\"OpenVM\""))
        assertTrue(script.contains("export USER=\"\$OPENVM_USERNAME\""))
        assertTrue(script.contains("export HOME=\"/home/\$OPENVM_USERNAME\""))
        // Root is never presented as the session identity.
        assertTrue(script.contains("\"\$OPENVM_USERNAME\" != \"root\""))
        // Parses as standalone sh.
        val dir = createTempDirectory("openvm-idscript").toFile()
        try {
            val f = File(dir, "identity.sh")
            f.writeText(script)
            assertEquals(0, ProcessBuilder("sh", "-n", f.absolutePath).start().waitFor())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun promptScriptPutsUsernameFirstAndAvoidsHostname() {
        val script = buildOpenVMPromptScript("OpenVM")
        // Guest username first; never the hostname (proot gethostname stays
        // localhost, so \h would show "localhost:~#"). The generator's raw
        // Kotlin string keeps literal double backslashes — the shell collapses
        // \\w so bash renders the working directory.
        assertTrue(script.contains("""PS1="${'$'}__ovm_u:\\w\\${'$'} """))
        // Starship/user themes own the prompt when present.
        assertTrue(script.contains("STARSHIP_SHELL"))
        val dir = createTempDirectory("openvm-ps1").toFile()
        try {
            val f = File(dir, "prompt.sh")
            f.writeText(script)
            assertEquals(0, ProcessBuilder("sh", "-n", f.absolutePath).start().waitFor())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun patchAlpineStockProfilePromptReplacesHostnamePrompt() {
        val rootfs = newRootfs()
        try {
            write(rootfs, "etc/alpine-release", "3.21.0\n")
            write(rootfs, "etc/profile", "export PS1='\\h:\\w\\$ '\n")
            // Top-level helper (not a ContainerRestoreEngine member/extension).
            val changed = patchAlpineStockProfilePrompt(rootfs, "OpenVM")
            assertTrue(changed)
            val profile = read(rootfs, "etc/profile")!!
            assertTrue(profile.contains("PS1=\"OpenVM:\\w\\$ \""))

            // Non-Alpine rootfs is left alone.
            val debian = newRootfs()
            try {
                write(debian, "etc/profile", "export PS1='\\h:\\w\\$ '\n")
                assertFalse(patchAlpineStockProfilePrompt(debian, "OpenVM"))
            } finally {
                debian.deleteRecursively()
            }
        } finally {
            rootfs.deleteRecursively()
        }
    }
}
