package com.openvm

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Clone-environment progress state on [MainViewModel]: begin/update/end
 * transitions plus the cross-thread cancel flag reset.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MainViewModelCloneStateTest {

    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        viewModel = MainViewModel(ApplicationProvider.getApplicationContext<Application>())
    }

    /** Runs tasks posted to the main looper by updateCloneProgress. */
    private fun flushMainThread() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun beginCloneActivatesTrackingAndResetsPreviousCancelAndError() {
        viewModel.requestCloneCancel()
        viewModel.endClone("previous failure")
        viewModel.beginClone("Alpine copy")
        assertFalse("a fresh clone clears a stale cancel request", viewModel.isCloneCancelRequested())
        assertTrue(viewModel.cloneProgressActive)
        assertEquals("Alpine copy", viewModel.cloneProgressName)
        assertEquals(0, viewModel.cloneProgressPercent)
        assertNull(viewModel.cloneProgressError)
    }

    @Test
    fun updateCloneProgressClampsAndPostsToTheMainThread() {
        viewModel.beginClone("Debian copy")
        viewModel.updateCloneProgress(42)
        flushMainThread()
        assertEquals(42, viewModel.cloneProgressPercent)

        viewModel.updateCloneProgress(150)
        flushMainThread()
        assertEquals("percent must clamp to 100", 100, viewModel.cloneProgressPercent)

        viewModel.updateCloneProgress(-7)
        flushMainThread()
        assertEquals("percent must clamp to 0", 0, viewModel.cloneProgressPercent)
    }

    @Test
    fun progressTicksAreIgnoredAfterEndClone() {
        viewModel.beginClone("x")
        viewModel.endClone(null)
        assertFalse(viewModel.cloneProgressActive)
        viewModel.updateCloneProgress(77)
        flushMainThread()
        assertEquals("no state changes once the clone finished", 0, viewModel.cloneProgressPercent)
    }

    @Test
    fun endCloneSuccessClearsTheDialogState() {
        viewModel.beginClone("x")
        viewModel.updateCloneProgress(50)
        flushMainThread()
        viewModel.endClone(null)
        assertFalse(viewModel.cloneProgressActive)
        assertEquals(0, viewModel.cloneProgressPercent)
        assertNull(viewModel.cloneProgressError)
    }

    @Test
    fun endCloneFailureSurfacesTheErrorDialog() {
        viewModel.beginClone("x")
        viewModel.endClone("Not enough free space")
        assertFalse(viewModel.cloneProgressActive)
        assertEquals("Not enough free space", viewModel.cloneProgressError)
    }

    @Test
    fun requestCloneCancelRaisesTheFlagUntilTheNextBeginClone() {
        viewModel.beginClone("x")
        assertFalse(viewModel.isCloneCancelRequested())
        viewModel.requestCloneCancel()
        assertTrue(viewModel.isCloneCancelRequested())
        viewModel.beginClone("x")
        assertFalse(viewModel.isCloneCancelRequested())
    }
}
