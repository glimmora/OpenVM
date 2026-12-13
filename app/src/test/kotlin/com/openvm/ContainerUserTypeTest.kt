package com.openvm

import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Session identity (userType) on [ContainerConfig]: JSON persistence, the
 * legacy-config default (sudo), the known-mode validator, and the wizard's
 * createNewContainer default parameter.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ContainerUserTypeTest {

    private lateinit var containerManager: ContainerManager

    @Before
    fun setUp() {
        containerManager = ContainerManager(ApplicationProvider.getApplicationContext())
    }

    private fun configFor(userType: String): ContainerConfig = ContainerConfig(
        id = "c1",
        distro = "debian",
        de = "xfce4",
        wm = "none",
        name = "My Debian",
        username = "user",
        software = listOf("firefox", "code"),
        createdAt = 1_700_000_000_000L,
        isInstalled = true,
        installRecommends = false,
        guiMode = "wayland",
        userType = userType
    )

    @Test
    fun jsonRoundTripPreservesAllThreeUserTypes() {
        for (mode in listOf(
            ContainerConfig.USER_TYPE_SUDO,
            ContainerConfig.USER_TYPE_ROOT,
            ContainerConfig.USER_TYPE_USER
        )) {
            val original = configFor(mode)
            val restored = ContainerConfig.fromJson(original.toJson())
            assertEquals("userType round-trip for $mode", mode, restored.userType)
            assertEquals("full config round-trip for $mode", original, restored)
        }
    }

    @Test
    fun toJsonAlwaysWritesTheUserTypeKey() {
        assertEquals(
            "user",
            configFor(ContainerConfig.USER_TYPE_USER).toJson().getString("userType")
        )
        assertEquals(
            "sudo",
            configFor(ContainerConfig.USER_TYPE_SUDO).toJson().getString("userType")
        )
    }

    @Test
    fun fromJsonDefaultsLegacyConfigsToSudo() {
        // A config saved before the feature wave has no userType at all.
        val legacy = JSONObject()
            .put("id", "legacy")
            .put("name", "Old install")
            .put("isInstalled", true)
        assertEquals(ContainerConfig.USER_TYPE_SUDO, ContainerConfig.fromJson(legacy).userType)
        // Configs with only the required id field behave the same.
        val bare = JSONObject().put("id", "bare")
        assertEquals(ContainerConfig.USER_TYPE_SUDO, ContainerConfig.fromJson(bare).userType)
    }

    @Test
    fun isKnownUserTypeAcceptsExactlyTheThreeModes() {
        val modes = listOf(
            ContainerConfig.USER_TYPE_SUDO,
            ContainerConfig.USER_TYPE_ROOT,
            ContainerConfig.USER_TYPE_USER
        )
        assertEquals(listOf("sudo", "root", "user"), modes)
        modes.forEach { assertTrue("known mode: $it", ContainerConfig.isKnownUserType(it)) }
    }

    @Test
    fun isKnownUserTypeRejectsNullUnknownAndEmptyValues() {
        assertFalse(ContainerConfig.isKnownUserType(null))
        assertFalse(ContainerConfig.isKnownUserType("admin"))
        assertFalse(ContainerConfig.isKnownUserType(""))
        // ids are lowercase-exact
        assertFalse(ContainerConfig.isKnownUserType("SUDO"))
        assertFalse(ContainerConfig.isKnownUserType("User"))
    }

    @Test
    fun memberHelpersMatchTheStoredUserType() {
        val user = configFor(ContainerConfig.USER_TYPE_USER)
        assertTrue(user.isUserMode())
        assertFalse(user.isRootMode())

        val root = configFor(ContainerConfig.USER_TYPE_ROOT)
        assertTrue(root.isRootMode())
        assertFalse(root.isUserMode())

        // sudo mode is neither restricted-user nor clean root
        val sudo = configFor(ContainerConfig.USER_TYPE_SUDO)
        assertFalse(sudo.isUserMode())
        assertFalse(sudo.isRootMode())
    }

    @Test
    fun constructorDefaultsUserTypeToSudo() {
        val config = ContainerConfig(
            id = "c2",
            distro = "alpine",
            de = "xfce4",
            wm = "none",
            name = "Alpine",
            username = "OpenVM",
            software = emptyList(),
            createdAt = 1L,
            isInstalled = false
        )
        assertEquals(ContainerConfig.USER_TYPE_SUDO, config.userType)
    }

    @Test
    fun createNewContainerDefaultsToSudoMode() {
        val created = containerManager.createNewContainer(
            distro = "debian",
            de = "xfce4",
            wm = "none",
            software = emptyList()
        )
        assertEquals(ContainerConfig.USER_TYPE_SUDO, created.userType)
        assertFalse(created.isUserMode())
        assertFalse(created.isRootMode())
    }

    @Test
    fun createNewContainerAcceptsTheWizardUserType() {
        val created = containerManager.createNewContainer(
            distro = "debian",
            de = "xfce4",
            wm = "none",
            software = emptyList(),
            username = "root",
            customName = "Rooted Debian",
            guiMode = "x11",
            userType = ContainerConfig.USER_TYPE_ROOT
        )
        assertEquals(ContainerConfig.USER_TYPE_ROOT, created.userType)
        assertTrue(created.isRootMode())
        // The whole config must survive registration intact.
        assertTrue(containerManager.addContainer(created))
        assertEquals(
            ContainerConfig.USER_TYPE_ROOT,
            containerManager.getContainer(created.id)?.userType
        )
    }
}
