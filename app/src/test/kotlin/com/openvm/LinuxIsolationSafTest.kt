package com.openvm

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Storage access is SAF-only since the permission trim: diagnostics report
 * the "saf" model and telemetry never asks for a storage grant again.
 */
class LinuxIsolationSafTest {

    @Test
    fun isolationReportsTheSafStorageModel() {
        assertEquals("saf", LinuxIsolation.STORAGE_MODEL)
    }

    @Test
    fun telemetryStorageStatusIsNotRequiredUnderSaf() {
        assertEquals("not_required (SAF)", TelemetryManager.storagePermissionStatus(Application()))
    }
}
