package com.openvm

import com.openvm.ui.sheets.shouldWriteContainerSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guard behind [com.openvm.ui.sheets.ContainerSettingsSheet] saves: the global
 * sheet always persists, a container sheet persists only while its container
 * exists — a container deleted while the sheet was open must not resurrect
 * the per-container prefs file that ContainerManager.removeContainer cleared.
 */
class ContainerSettingsPersistGuardTest {

    @Test
    fun globalSheetAlwaysWrites() {
        assertTrue(shouldWriteContainerSettings(containerId = null, containerExists = false))
        assertTrue(shouldWriteContainerSettings(containerId = null, containerExists = true))
    }

    @Test
    fun containerSheetWritesWhileTheContainerExists() {
        assertTrue(shouldWriteContainerSettings(containerId = "c1", containerExists = true))
    }

    @Test
    fun containerSheetSkipsTheSaveAfterTheContainerWasDeleted() {
        assertFalse(shouldWriteContainerSettings(containerId = "c1", containerExists = false))
    }
}
