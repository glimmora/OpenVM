package com.openvm

import com.openvm.ui.scrcpy.ScrcpySetupGuide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * In-app scrcpy (PC display mirroring) setup guide: commands must target this
 * build's application id, trim user-typed IPs, and every section must stay
 * well-formed so the sheet renders copyable, runnable commands.
 */
class ScrcpySetupGuideTest {

    @Test
    fun virtualDisplayCommandStartsOpenvmOnABigScreen() {
        assertTrue(
            ScrcpySetupGuide.CMD_VIRTUAL_DISPLAY.contains("--start-app=${ScrcpySetupGuide.PACKAGE_ID}")
        )
        assertTrue(ScrcpySetupGuide.CMD_VIRTUAL_DISPLAY.contains("--new-display=1920x1080"))
        assertTrue(ScrcpySetupGuide.CMD_VIRTUAL_DISPLAY.startsWith("scrcpy "))

        assertTrue(
            ScrcpySetupGuide.CMD_VIRTUAL_DISPLAY_WIFI.startsWith("scrcpy --tcpip")
        )
        assertTrue(
            ScrcpySetupGuide.CMD_VIRTUAL_DISPLAY_WIFI.contains(ScrcpySetupGuide.PACKAGE_ID)
        )
    }

    @Test
    fun adbConnectCommandTrimsTheHostAndKeepsThePort() {
        assertEquals("adb connect 192.168.1.5:5555", ScrcpySetupGuide.cmdAdbConnect(" 192.168.1.5 "))
        assertEquals("adb connect 10.0.0.2:5555", ScrcpySetupGuide.cmdAdbConnect("10.0.0.2"))
    }

    @Test
    fun quickCommandsAreCopyableAndNonEmpty() {
        assertTrue(ScrcpySetupGuide.quickCommands.isNotEmpty())
        ScrcpySetupGuide.quickCommands.forEach { cmd ->
            assertTrue("label missing for ${cmd.command}", cmd.label.isNotBlank())
            assertFalse("command must not be blank", cmd.command.isBlank())
        }
        // The simple mirror fallback must work on any scrcpy version.
        assertEquals("scrcpy", ScrcpySetupGuide.CMD_SIMPLE)
    }

    @Test
    fun guideWalksThroughAllPlatformsAndTroubleshooting() {
        val titles = ScrcpySetupGuide.orderedSections.map { it.title }
        assertTrue("guide must include troubleshooting", titles.any { it.contains("Troubleshooting", ignoreCase = true) })
        assertTrue(ScrcpySetupGuide.orderedSections.size >= 5)

        assertEquals(
            listOf("windows", "macos", "linux"),
            ScrcpySetupGuide.platformInstalls.map { it.id }
        )
        ScrcpySetupGuide.platformInstalls.forEach { platform ->
            assertTrue("${platform.id} needs install steps", platform.steps.isNotEmpty())
            assertTrue("${platform.id} needs commands", platform.commands.isNotEmpty())
            assertTrue("${platform.id} doc must be https", platform.docUrl.startsWith("https://"))
        }

        // Failure handling must be part of the walkthrough.
        val troubleshooting = ScrcpySetupGuide.orderedSections.last { it.title.contains("Troubleshooting", ignoreCase = true) }
        assertTrue(
            troubleshooting.body.contains("unauthorized", ignoreCase = true)
        )
    }

    @Test
    fun limitationsAndLinksAreWellFormed() {
        assertTrue(ScrcpySetupGuide.limitations.isNotEmpty())
        ScrcpySetupGuide.orderedSections.forEach { step ->
            step.linkUrl?.let { assertTrue(it.startsWith("https://")) }
        }
        assertTrue(ScrcpySetupGuide.OFFICIAL_REPO.startsWith("https://"))
        assertTrue(ScrcpySetupGuide.PLATFORM_TOOLS.startsWith("https://"))
    }
}
