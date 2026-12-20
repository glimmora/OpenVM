package com.openvm

import android.app.Activity
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * PiP entry guard rails ([PipHelpers] contract: "Never throws — enter PiP
 * failures are logged and ignored"): refuses a finishing activity and never
 * crashes on a default environment (no PiP feature / permission).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PipHelpersTest {

    @Test
    fun finishingActivityNeverEntersPip() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.finish()

        assertFalse(activity.safeEnterPictureInPicture())
    }

    @Test
    fun pipEntryNeverThrowsOnADefaultEnvironment() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        // Whatever the emulator reports for the PiP feature / app-op, the
        // helper must degrade gracefully instead of crashing the GUI session.
        activity.safeEnterPictureInPicture()

        assertFalse(activity.isFinishing)
        assertFalse(activity.isDestroyed)
    }
}
