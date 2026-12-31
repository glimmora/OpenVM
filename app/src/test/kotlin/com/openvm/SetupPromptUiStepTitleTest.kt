package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Step titles for the interactive setup prompts ([SetupPromptUi.getStepTitle]).
 */
class SetupPromptUiStepTitleTest {

    @Test
    fun wizardStepsHaveSpecificTitles() {
        assertEquals(
            "Choose Installation Mode",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_INSTALL_MODE)
        )
        assertEquals(
            "Select Linux Distribution",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_DISTRO)
        )
        assertEquals(
            "Choose Desktop Environment",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_DE)
        )
        assertEquals(
            "Select UI Style / Theme",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_STYLE)
        )
        assertEquals(
            "Choose Window Manager",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_WM)
        )
        assertEquals(
            "Configure User Account",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.CONFIGURE_USER)
        )
        assertEquals(
            "Hardware Acceleration",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.HARDWARE_ACCEL)
        )
        assertEquals(
            "Select Vulkan / GPU Driver",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_GPU_DRIVER)
        )
        assertEquals(
            "Select OpenGL Backend",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_OPENGL_BACKEND)
        )
        assertEquals(
            "Select Primary Shell",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_SHELL)
        )
        assertEquals(
            "Select Zsh Theme",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_ZSH_THEME)
        )
        assertEquals(
            "Select Nerd Font",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_FONT)
        )
        assertEquals(
            "Select Additional Software",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_SOFTWARE)
        )
        assertEquals(
            "System Requirements Check",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.CHECK_COMPATIBILITY)
        )
        assertEquals(
            "Select Your Region",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_REGION)
        )
        assertEquals(
            "Select Fastest Mirror",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SELECT_MIRROR)
        )
        assertEquals(
            "Installing System Core",
            SetupPromptUi.getStepTitle(Bootstrap.SetupStep.INSTALLING)
        )
    }

    @Test
    fun terminalStatesFallBackToActionRequired() {
        assertEquals("Action Required", SetupPromptUi.getStepTitle(Bootstrap.SetupStep.IDLE))
        assertEquals("Action Required", SetupPromptUi.getStepTitle(Bootstrap.SetupStep.ERROR))
        assertEquals("Action Required", SetupPromptUi.getStepTitle(Bootstrap.SetupStep.SUCCESS))
    }

    @Test
    fun everySetupStepHasATitle() {
        // Exhaustiveness guard: adding a new step must not silently render
        // an empty/odd title (the when's else branch covers it, but titles
        // for interactive steps should stay explicit).
        for (step in Bootstrap.SetupStep.entries) {
            val title = SetupPromptUi.getStepTitle(step)
            assertTrue("getStepTitle(${step.name}) must not be blank", title.isNotBlank())
        }
    }
}
