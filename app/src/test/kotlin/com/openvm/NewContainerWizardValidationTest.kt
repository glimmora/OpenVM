package com.openvm

import com.openvm.ui.sheets.IDENTITY_PROOT_NOTE
import com.openvm.ui.sheets.IdentityMode
import com.openvm.ui.sheets.DEFAULT_WIZARD_USERNAME
import com.openvm.ui.sheets.SHELL_CHOICES
import com.openvm.ui.sheets.USERNAME_MAX_LENGTH
import com.openvm.ui.sheets.desktops
import com.openvm.ui.sheets.identityDescription
import com.openvm.ui.sheets.identityOptions
import com.openvm.ui.sheets.identityTitle
import com.openvm.ui.sheets.isValidHostname
import com.openvm.ui.sheets.isValidLinuxUsername
import com.openvm.ui.sheets.usernameValidationError
import com.openvm.ui.sheets.variantDescFor
import com.openvm.ui.sheets.variantLabelFor
import com.openvm.ui.sheets.variantOptionsForCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wizard-model contracts for the account step (I-04): username/hostname
 * validation used to gate the account step, the variant chip builder backed
 * by the image catalog, and the identity-mode copy shown to the user.
 */
class NewContainerWizardValidationTest {

    // ── username validation ───────────────────────────────────────────────

    @Test
    fun linuxUsernameValidationAcceptsPosixNames() {
        for (good in listOf("openvm", "a", "_build", "dev-01_x", "user123")) {
            assertTrue("expected valid: $good", isValidLinuxUsername(good))
            assertNull("expected no error: $good", usernameValidationError(good))
        }
    }

    @Test
    fun linuxUsernameValidationRejectsBadNames() {
        for (bad in listOf(
            "", "1abc", "-abc", "Upper", "with space", "with:colon",
            "with\$dollar", "a".repeat(USERNAME_MAX_LENGTH + 1)
        )) {
            assertFalse("expected invalid: '$bad'", isValidLinuxUsername(bad))
        }
    }

    @Test
    fun linuxUsernameValidationMessages() {
        assertNull(usernameValidationError(""))
        assertEquals(
            "Max $USERNAME_MAX_LENGTH characters",
            usernameValidationError("a".repeat(USERNAME_MAX_LENGTH + 1))
        )
        assertEquals(
            "Must start with a letter or _",
            usernameValidationError("1abc")
        )
        assertEquals(
            "Only a–z, 0-9, _ and - allowed",
            usernameValidationError("abc def")
        )
    }

    @Test
    fun defaultWizardUsernameIsPosixSafe() {
        // The default must itself pass the validator the wizard enforces.
        assertTrue(isValidLinuxUsername(DEFAULT_WIZARD_USERNAME))
        assertTrue(SHELL_CHOICES.contains("/bin/bash"))
        assertTrue(SHELL_CHOICES.all { it.startsWith("/") })
    }

    // ── hostname validation ───────────────────────────────────────────────

    @Test
    fun hostnameValidation() {
        // Optional field: empty is allowed.
        assertTrue(isValidHostname(""))
        assertTrue(isValidHostname("openvm"))
        assertTrue(isValidHostname("openvm-1"))
        assertTrue(isValidHostname("a".repeat(63)))
        assertFalse(isValidHostname("-openvm"))
        assertFalse(isValidHostname("openvm-"))
        assertFalse(isValidHostname("open vm"))
        assertFalse(isValidHostname("open_vm"))
        assertFalse(isValidHostname("a".repeat(64)))
    }

    // ── identity options & honest copy ────────────────────────────────────

    @Test
    fun identityOptionsMapOneToOneToContainerUserTypes() {
        assertEquals(
            listOf(
                ContainerConfig.USER_TYPE_SUDO,
                ContainerConfig.USER_TYPE_ROOT,
                ContainerConfig.USER_TYPE_USER
            ),
            identityOptions.map { it.id }
        )
        // First option is the recommended default (sudo mode).
        assertEquals(ContainerConfig.USER_TYPE_SUDO, identityOptions.first().id)
        // Restricted mode explains what is actually blocked.
        assertTrue(
            identityOptions.first { it.id == ContainerConfig.USER_TYPE_USER }.desc.contains("unavailable")
        )
    }

    @Test
    fun identityModeRoundTripAndDefaults() {
        assertEquals(IdentityMode.Regular, IdentityMode.fromId("regular"))
        assertEquals(IdentityMode.Root, IdentityMode.fromId("root"))
        assertEquals(IdentityMode.Restricted, IdentityMode.fromId("restricted"))
        // Unknown / null degrade to Regular (recommended default).
        assertEquals(IdentityMode.Regular, IdentityMode.fromId("admin"))
        assertEquals(IdentityMode.Regular, IdentityMode.fromId(null))
        assertEquals(IdentityMode.Regular, IdentityMode.fromId(""))
    }

    @Test
    fun identityCopyIsHonestAboutPrivileges() {
        assertTrue(identityTitle(IdentityMode.Regular).contains("sudo"))
        assertTrue(identityTitle(IdentityMode.Restricted).contains("no sudo"))
        assertTrue(identityDescription(IdentityMode.Regular).contains("sudo"))
        // Root mode must warn about full privileges.
        assertTrue(identityDescription(IdentityMode.Root).contains("full container privileges"))
        // Restricted mode must say what stops working.
        assertTrue(identityDescription(IdentityMode.Restricted).contains("package installs"))
        // Every mode carries the PRoot-emulation disclosure.
        assertTrue(IDENTITY_PROOT_NOTE.contains("emulated"))
        assertTrue(IDENTITY_PROOT_NOTE.contains("Android still sandboxes"))
    }

    // ── variant chips from the catalog manifest ───────────────────────────

    private fun manifestJson(): String = """
        {
          "schema": 2,
          "latest": "v1.1.0",
          "images": [
            {
              "id": "deb-min", "version": "1.1.0", "tag": "v1.1.0",
              "filename": "debian-minimal.tar.gz",
              "url": "https://cdn.example/debian-minimal.tar.gz",
              "sha256": "aa", "size_bytes": ${320L * 1024 * 1024},
              "arch": "aarch64", "distro": "Debian", "desktop": "minimal"
            },
            {
              "id": "deb-xfce", "version": "1.1.0", "tag": "v1.1.0",
              "filename": "debian-xfce.tar.gz",
              "url": "https://cdn.example/debian-xfce.tar.gz",
              "sha256": "bb", "size_bytes": ${780L * 1024 * 1024},
              "arch": "aarch64", "distro": "Debian", "desktop": "xfce"
            },
            {
              "id": "deb-xfce-old", "version": "1.0.0", "tag": "v1.0.0",
              "filename": "debian-xfce-1.0.0.tar.gz",
              "url": "https://cdn.example/debian-xfce-1.0.0.tar.gz",
              "sha256": "cc", "size_bytes": ${800L * 1024 * 1024},
              "arch": "aarch64", "distro": "Debian", "desktop": "xfce"
            },
            {
              "id": "alp-min", "version": "1.1.0", "tag": "v1.1.0",
              "filename": "alpine-minimal.tar.gz",
              "url": "https://cdn.example/alpine-minimal.tar.gz",
              "sha256": "dd", "size_bytes": ${60L * 1024 * 1024},
              "arch": "aarch64", "distro": "Alpine", "desktop": "minimal"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun variantChipsShowPublishedVariantsWithSmallestSize() {
        val manifest = ContainerImageCatalog.parse(manifestJson())
        val variants = variantOptionsForCatalog(manifest, "debian")
        val byId = variants.associateBy { it.id }

        // Minimal sorts first, XFCE second (recommended), unpublished disabled.
        assertEquals("none", variants.first().id)
        assertEquals(listOf("none", "xfce4"), variants.take(2).map { it.id })

        assertTrue(byId.getValue("none").available)
        assertEquals("320 MB", byId.getValue("none").sizeLabel)
        assertTrue(byId.getValue("xfce4").available)
        // Two debian/xfce images: the smaller size wins on the chip.
        assertEquals("780 MB", byId.getValue("xfce4").sizeLabel)
        assertTrue("xfce4 is the recommended desktop", byId.getValue("xfce4").recommended)
        assertFalse(byId.getValue("none").recommended)

        // Unpublished variants render disabled, not hidden.
        for (unpublished in listOf("mate", "lxqt", "kde", "ubuntu-de", "hyprland")) {
            assertFalse("'$unpublished' must be disabled", byId.getValue(unpublished).available)
            assertNull(byId.getValue(unpublished).sizeLabel)
        }
    }

    @Test
    fun variantChipsAreDistroScoped() {
        val manifest = ContainerImageCatalog.parse(manifestJson())
        val alpine = variantOptionsForCatalog(manifest, "alpine")
        // The alpine minimal image is 60 MB in this manifest — Debian's 320 MB
        // chip must not leak across distros.
        assertEquals("60 MB", alpine.first { it.id == "none" }.sizeLabel)
        // Debian-only desktop images must not leak into the Alpine picker.
        val debianXfce = variantOptionsForCatalog(manifest, "debian")
            .first { it.id == "xfce4" }
        assertEquals("780 MB", debianXfce.sizeLabel)
        // Unknown distro → nothing published, all chips disabled but present.
        val ghost = variantOptionsForCatalog(manifest, "fedora")
        assertTrue(ghost.isNotEmpty())
        assertTrue(ghost.none { it.available })
    }

    @Test
    fun variantChipsWithoutManifestStillListStaticDesktops() {
        val variants = variantOptionsForCatalog(null, "debian")
        // Every static desktop id is offered (disabled) even without a catalog.
        assertTrue(variants.map { it.id }.containsAll(desktops.map { it.id } + "none"))
        assertTrue(variants.none { it.available })
    }

    @Test
    fun variantLabelsAndDescriptionsMatchTheChips() {
        assertEquals("Minimal", variantLabelFor("none"))
        assertEquals("XFCE", variantLabelFor("xfce4"))
        assertEquals("XFCE", variantLabelFor("xfce"))
        assertEquals("MATE", variantLabelFor("mate"))
        assertEquals("LXQt", variantLabelFor("lxqt"))
        assertEquals("KDE Plasma", variantLabelFor("kde"))
        assertEquals("Ubuntu Desktop", variantLabelFor("ubuntu-de"))
        assertEquals("Hyprland", variantLabelFor("hyprland"))
        assertEquals("Something", variantLabelFor("something"))

        assertTrue(variantDescFor("none").contains("Terminal only"))
        assertTrue(variantDescFor("xfce4").contains("Light desktop"))
    }
}
