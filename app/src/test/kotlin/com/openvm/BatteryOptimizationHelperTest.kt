package com.openvm

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Battery-optimization exemption flow (audit I-05): the request fires the
 * system exemption dialog scoped to this package and never throws; a fresh
 * install is not exempt from Doze.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BatteryOptimizationHelperTest {

    @Test
    fun requestExemptionOpensTheSystemDialogForThisPackage() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        BatteryOptimizationHelper.requestExemption(activity)

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("a settings intent must be started", started)
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, started!!.action)
        assertEquals(Uri.parse("package:${activity.packageName}"), started.data)
    }

    @Test
    fun isIgnoredDefaultsToNotExemptAndNeverThrows() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Fresh install: the app is NOT exempt from Doze yet.
        assertFalse(BatteryOptimizationHelper.isIgnored(context))
    }

    @Test
    fun requestExemptionIsSafeToCallRepeatedly() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        repeat(3) { BatteryOptimizationHelper.requestExemption(activity) }
        // Each call resolves to a settings intent; no exception escapes.
        assertNotNull(shadowOf(activity).nextStartedActivity)
    }
}
