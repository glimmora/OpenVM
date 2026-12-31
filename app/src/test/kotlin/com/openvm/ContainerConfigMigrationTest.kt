package com.openvm

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ContainerConfig defaults & version migration: provisioning-field round
 * trips (null ↔ empty string), identity-mode vocabulary mapping, unknown
 * userType degradation, and install-recovery flag persistence — the paths
 * older persisted configs take through [ContainerConfig.fromJson].
 */
class ContainerConfigMigrationTest {

    private fun baseJson(): JSONObject = JSONObject()
        .put("id", "c1")
        .put("name", "My Container")

    @Test
    fun provisioningFieldsRoundTripThroughJson() {
        val original = ContainerConfig(
            id = "c1",
            distro = "debian",
            de = "xfce4",
            wm = "none",
            name = "My Debian",
            username = "openvm",
            software = emptyList(),
            createdAt = 1L,
            isInstalled = true,
            defaultUser = "openvm",
            hostname = "debby",
            defaultShell = "/bin/zsh",
            accountProvisioned = true,
            rootPasswordSet = true
        )
        val restored = ContainerConfig.fromJson(original.toJson())
        assertEquals(original, restored)
        assertEquals("openvm", restored.defaultUser)
        assertEquals("debby", restored.hostname)
        assertEquals("/bin/zsh", restored.defaultShell)
        assertTrue(restored.accountProvisioned)
        assertTrue(restored.rootPasswordSet)
    }

    @Test
    fun emptyProvisioningStringsDeserializeToNull() {
        val json = baseJson()
            .put("defaultUser", "")
            .put("hostname", "")
            .put("defaultShell", "")
        val cfg = ContainerConfig.fromJson(json)
        assertNull(cfg.defaultUser)
        assertNull(cfg.hostname)
        assertNull(cfg.defaultShell)
    }

    @Test
    fun legacyConfigsWithoutProvisioningKeysGetDefaults() {
        val cfg = ContainerConfig.fromJson(baseJson())
        assertNull(cfg.defaultUser)
        assertNull(cfg.hostname)
        assertNull(cfg.defaultShell)
        assertFalse(cfg.accountProvisioned)
        assertFalse(cfg.rootPasswordSet)
        assertFalse(cfg.installFailed)
    }

    @Test
    fun installFailedSurvivesTheRoundTrip() {
        val cfg = ContainerConfig.fromJson(baseJson().put("installFailed", true))
        assertTrue(cfg.installFailed)

        val restored = ContainerConfig.fromJson(cfg.copy(isInstalled = true).toJson())
        assertTrue("flag persists through save/load", restored.installFailed)
    }

    @Test
    fun identityModeMapsTheCanonicalUserTypes() {
        assertEquals(
            ContainerConfig.IDENTITY_MODE_SUDOER,
            ContainerConfig(
                id = "c", distro = "alpine", de = "none", wm = "none", name = "n",
                username = "u", software = emptyList(), createdAt = 1L, isInstalled = false,
                userType = ContainerConfig.USER_TYPE_SUDO
            ).identityMode
        )
        assertEquals(
            ContainerConfig.IDENTITY_MODE_ROOT,
            ContainerConfig(
                id = "c", distro = "alpine", de = "none", wm = "none", name = "n",
                username = "u", software = emptyList(), createdAt = 1L, isInstalled = false,
                userType = ContainerConfig.USER_TYPE_ROOT
            ).identityMode
        )
        assertEquals(
            ContainerConfig.IDENTITY_MODE_RESTRICTED,
            ContainerConfig(
                id = "c", distro = "alpine", de = "none", wm = "none", name = "n",
                username = "u", software = emptyList(), createdAt = 1L, isInstalled = false,
                userType = ContainerConfig.USER_TYPE_USER
            ).identityMode
        )
    }

    @Test
    fun userTypeForIdentityModeRoundTripsEveryVocabularyWord() {
        assertEquals(ContainerConfig.USER_TYPE_ROOT, ContainerConfig.userTypeForIdentityMode("root"))
        assertEquals(ContainerConfig.USER_TYPE_USER, ContainerConfig.userTypeForIdentityMode("restricted"))
        // sudoer and any unknown word degrade to the sudo default.
        assertEquals(ContainerConfig.USER_TYPE_SUDO, ContainerConfig.userTypeForIdentityMode("sudoer"))
        assertEquals(ContainerConfig.USER_TYPE_SUDO, ContainerConfig.userTypeForIdentityMode(""))
        assertEquals(ContainerConfig.USER_TYPE_SUDO, ContainerConfig.userTypeForIdentityMode("admin"))
    }

    @Test
    fun unknownUserTypeIsPreservedButDegradesToSudoerBehavior() {
        // A config written by a newer/typo'd build keeps its raw userType, but
        // every consumer normalizes through identityMode → sudoer fallback.
        val cfg = ContainerConfig.fromJson(baseJson().put("userType", "poweruser"))
        assertEquals("poweruser", cfg.userType)
        assertEquals(ContainerConfig.IDENTITY_MODE_SUDOER, cfg.identityMode)
        assertFalse(cfg.isUserMode())
        assertFalse(cfg.isRootMode())
    }
}
