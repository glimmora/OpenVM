package com.openvm

import com.openvm.ui.sheets.identityOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SESSION IDENTITY picker options in the New Container wizard: exactly three
 * cards, sudo first (the default), ids mapping 1:1 to ContainerConfig.userType.
 */
class IdentityOptionsTest {

    @Test
    fun exactlyThreeOptionsWithSudoFirst() {
        assertEquals(3, identityOptions.size)
        assertEquals(ContainerConfig.USER_TYPE_SUDO, identityOptions.first().id)
    }

    @Test
    fun idsMatchTheContainerConfigUserTypeConstants() {
        assertEquals(
            listOf(
                ContainerConfig.USER_TYPE_SUDO,
                ContainerConfig.USER_TYPE_ROOT,
                ContainerConfig.USER_TYPE_USER
            ),
            identityOptions.map { it.id }
        )
        // every card produces a storable config value
        identityOptions.forEach { assertTrue(ContainerConfig.isKnownUserType(it.id)) }
    }

    @Test
    fun labelsAreUniqueAndHintsOnlyOnTheRestrictedCard() {
        identityOptions.forEach { option ->
            assertTrue("label must not be blank", option.label.isNotBlank())
            assertTrue("description must not be blank", option.desc.isNotBlank())
        }
        assertEquals(
            "labels must be unique in the picker",
            identityOptions.size,
            identityOptions.map { it.label }.toSet().size
        )
        // default cards carry no extra hint
        assertNull(identityOptions[0].hint)
        assertNull(identityOptions[1].hint)
        val restricted = identityOptions[2]
        assertEquals(ContainerConfig.USER_TYPE_USER, restricted.id)
        assertTrue(
            "restricted-user card should explain the mode",
            !restricted.hint.isNullOrBlank()
        )
    }

    @Test
    fun sudoCardIsPresentedAsTheRecommendedDefault() {
        val sudoCard = identityOptions.first()
        assertEquals(ContainerConfig.USER_TYPE_SUDO, sudoCard.id)
        assertTrue(sudoCard.label.contains("recommended", ignoreCase = true))
        assertTrue(sudoCard.desc.contains("sudo"))
    }
}
