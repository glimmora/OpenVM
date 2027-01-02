package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sshd port/service plumbing ([GuestServices]): the setup chain rewrites
 * sshd_config deterministically, the stop chain never blocks removal, and
 * the boot scripts stay idempotent.
 */
class GuestServicesTest {

    @Test
    fun sshdListensOnTheRootlessSafePort8022() {
        // Ports < 1024 cannot be bound by the unprivileged app uid (proot
        // shares the Android network namespace) — 8022 is the convention.
        assertEquals(8022, GuestServices.SSH_PORT)
    }

    @Test
    fun setupCommandConfiguresPortPasswordAuthAndNoPamThenStarts() {
        val cmd = GuestServices.buildSshdSetupCommand()
        // Host keys + privilege separation dir + config rewrite + validate + start.
        assertTrue(cmd.startsWith("ssh-keygen -A"))
        assertTrue(cmd.contains("mkdir -p /run/sshd"))
        // sshd_config is first-match-wins: active lines must be retired
        // before the OpenVM block is appended.
        assertTrue(cmd.contains("s/^[[:space:]]*Port[[:space:]].*"))
        assertTrue(cmd.contains("s/^[[:space:]]*PasswordAuthentication[[:space:]].*"))
        assertTrue(cmd.contains("s/^[[:space:]]*UsePAM[[:space:]].*"))
        assertTrue(cmd.contains("Port ${GuestServices.SSH_PORT}"))
        assertTrue(cmd.contains("PasswordAuthentication yes"))
        assertTrue(cmd.contains("UsePAM no"))
        // Absolute-path resolution (sshd refuses relative re-exec) and start.
        assertTrue(cmd.contains("command -v sshd"))
        assertTrue(cmd.contains("\"\$SSHD_BIN\" -t"))
        assertTrue(cmd.contains("pidof sshd"))
        assertTrue(cmd.endsWith("\"\$SSHD_BIN\"; }"))
    }

    @Test
    fun setupCommandNeverQuotesNestedCommandSubstitutions() {
        val cmd = GuestServices.buildSshdSetupCommand()
        // $(pidof sshd) must reach the shell unescaped for the HUP path.
        assertTrue(cmd.contains("kill -HUP \$(pidof sshd)"))
        assertFalse(cmd.contains("\\\$SSHD_BIN"))
    }

    @Test
    fun stopCommandIsFailureTolerant() {
        val cmd = GuestServices.buildSshdStopCommand()
        // Kills a live daemon but never fails when sshd is already gone.
        assertTrue(cmd.contains("pidof sshd"))
        assertTrue(cmd.contains("|| true"))
        // Retires the services marker entry guest-side too.
        assertTrue(cmd.contains("/${GuestServices.SERVICES_MARKER_REL}"))
        assertTrue(cmd.contains("sed -i"))
    }

    @Test
    fun servicesScriptIsIdempotentAndReadsTheMarker() {
        val script = GuestServices.guestServicesScriptContent()
        assertTrue(script.startsWith("#!/bin/sh"))
        assertTrue(script.contains("MARKER=/${GuestServices.SERVICES_MARKER_REL}"))
        assertTrue(script.contains("[ -r \"\$MARKER\" ] || exit 0"))
        // Only starts sshd when it is not already running.
        assertTrue(script.contains("if ! pidof sshd >/dev/null 2>&1"))
        assertTrue(script.contains("\"\$SSH_BIN\" 2>/dev/null || true"))
        assertTrue(script.trimEnd().endsWith("exit 0"))
    }

    @Test
    fun profileHookGuardsOnTheStarterExisting() {
        val hook = GuestServices.guestServicesProfileHookContent()
        assertTrue(hook.contains("[ -x /usr/local/bin/openvm-services ]"))
        assertTrue(hook.contains("|| true"))
    }

    @Test
    fun markerContentIsOneServicePerLine() {
        assertEquals("sshd\n", GuestServices.servicesMarkerContent(listOf("sshd")))
        // Blank ids are dropped entirely; the Set-based host writer dedupes.
        assertEquals("sshd\nsshd\n", GuestServices.servicesMarkerContent(listOf("sshd", "sshd", "", " ")))
        assertTrue(GuestServices.servicesMarkerContent(emptyList()).isEmpty())
    }

    @Test
    fun sshdEnabledReadsContainerSoftwareRecords() {
        assertTrue(GuestServices.sshdEnabled(listOf("sshd", "htop")))
        assertFalse(GuestServices.sshdEnabled(listOf("htop")))
        assertFalse(GuestServices.sshdEnabled(emptyList()))
    }

    @Test
    fun sshdPackageNamesPerPackageManager() {
        // Server split package on the apt/dnf families; combined metapackage
        // everywhere else. Source distros get no tile.
        assertEquals("openssh-server", SoftwarePackageManager.packageNameFor("sshd", "apt"))
        assertEquals("openssh-server", SoftwarePackageManager.packageNameFor("sshd", "dnf"))
        assertEquals("openssh", SoftwarePackageManager.packageNameFor("sshd", "pacman"))
        assertEquals("openssh", SoftwarePackageManager.packageNameFor("sshd", "apk"))
        assertEquals("openssh", SoftwarePackageManager.packageNameFor("sshd", "zypper"))
        assertEquals("openssh", SoftwarePackageManager.packageNameFor("sshd", "xbps"))
        org.junit.Assert.assertNull(SoftwarePackageManager.packageNameFor("sshd", "nix"))
        org.junit.Assert.assertNull(SoftwarePackageManager.packageNameFor("sshd", "guix"))
    }

    @Test
    fun sshdRidesTheCatalogWithAServiceDescription() {
        val entry = com.openvm.ui.components.SoftwareCatalog.defaultCatalogue()
            .first { it.id == GuestServices.SSHD_ID }
        assertTrue(entry.description.contains(GuestServices.SSH_PORT.toString()))
    }
}
