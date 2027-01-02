package com.openvm

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [SoftwareManagerMode] enum + [MainViewModel] software-sheet state
 * transitions (defaults, open/close, mode switch) — pure JVM, no Robolectric.
 */
class SoftwareManagerModeTest {

    @Test
    fun modeEnumCoversExactlyInstallAndRemove() {
        assertEquals(listOf("INSTALL", "REMOVE"), SoftwareManagerMode.entries.map { it.name })
        assertEquals(SoftwareManagerMode.INSTALL, SoftwareManagerMode.valueOf("INSTALL"))
        assertEquals(SoftwareManagerMode.REMOVE, SoftwareManagerMode.valueOf("REMOVE"))
    }

    @Test
    fun viewModelSoftwareSheetDefaultsAreHiddenInstall() {
        val viewModel = MainViewModel(Application())
        assertNull(viewModel.showSoftwareManagerForId)
        assertEquals(SoftwareManagerMode.INSTALL, viewModel.softwareManagerMode)
    }

    @Test
    fun viewModelSoftwareSheetOpensInRequestedModeAndCloses() {
        val viewModel = MainViewModel(Application())

        // Open for install.
        viewModel.softwareManagerMode = SoftwareManagerMode.INSTALL
        viewModel.showSoftwareManagerForId = "container-1"
        assertEquals("container-1", viewModel.showSoftwareManagerForId)
        assertEquals(SoftwareManagerMode.INSTALL, viewModel.softwareManagerMode)

        // Dismiss.
        viewModel.showSoftwareManagerForId = null
        assertNull(viewModel.showSoftwareManagerForId)

        // Re-open for remove (kebab "Remove software").
        viewModel.softwareManagerMode = SoftwareManagerMode.REMOVE
        viewModel.showSoftwareManagerForId = "container-2"
        assertEquals("container-2", viewModel.showSoftwareManagerForId)
        assertEquals(SoftwareManagerMode.REMOVE, viewModel.softwareManagerMode)
    }
}
