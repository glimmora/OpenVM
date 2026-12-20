package com.openvm

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Settings navigation defaults (MainViewModel): the settings list → detail
 * pages (GlobalSettingsSheet sections, Experimental, Big screen) must all
 * start closed with no stale section, so a fresh composition never shows a
 * leftover detail page over the settings list.
 */
class MainViewModelSettingsNavDefaultsTest {

    @Test
    fun settingsDetailPagesStartClosed() {
        val viewModel = MainViewModel(Application())

        assertEquals(Screen.HOME, viewModel.currentScreen)
        assertFalse(viewModel.showGlobalSettingsState)
        assertNull(viewModel.globalSettingsSectionState)
        assertFalse(viewModel.showBigScreenSettingsState)
        assertFalse(viewModel.showExperimentalSettingsState)
        assertFalse(viewModel.showLearnMoreState)
        assertNull(viewModel.showContainerSettingsForId)
    }

    @Test
    fun settingsSectionStateCanBeSetAndClearedForListDetailContinuity() {
        val viewModel = MainViewModel(Application())

        // MainScreen routes SettingsScrollContent sections through this state.
        listOf("output", "keyboard", "pointer", "other").forEach { section ->
            viewModel.globalSettingsSectionState = section
            viewModel.showGlobalSettingsState = true
            assertEquals(section, viewModel.globalSettingsSectionState)
            // Back handling closes the page but must not resurrect a stale one.
            viewModel.showGlobalSettingsState = false
            assertEquals(section, viewModel.globalSettingsSectionState)
            viewModel.globalSettingsSectionState = null
            assertNull(viewModel.globalSettingsSectionState)
        }
    }
}
