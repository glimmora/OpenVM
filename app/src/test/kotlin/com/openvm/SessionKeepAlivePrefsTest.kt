package com.openvm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * User preference for background session keep-alive: defaults to ON, stored
 * under "session_keep_alive" in the shared openvm_settings preferences.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SessionKeepAlivePrefsTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("openvm_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun keepAliveDefaultsToEnabled() {
        assertTrue(SessionKeepAlivePrefs.isKeepAliveEnabled(context))
    }

    @Test
    fun disablingKeepAlivePersists() {
        SessionKeepAlivePrefs.setKeepAliveEnabled(context, false)
        assertFalse(SessionKeepAlivePrefs.isKeepAliveEnabled(context))
        // persisted in the shared settings file under the documented key
        assertFalse(
            context.getSharedPreferences("openvm_settings", Context.MODE_PRIVATE)
                .getBoolean("session_keep_alive", true)
        )
    }

    @Test
    fun reEnablingKeepAlivePersistsAndTheKeyStaysStable() {
        assertEquals("session_keep_alive", SessionKeepAlivePrefs.KEY_KEEP_ALIVE)
        SessionKeepAlivePrefs.setKeepAliveEnabled(context, false)
        SessionKeepAlivePrefs.setKeepAliveEnabled(context, true)
        assertTrue(SessionKeepAlivePrefs.isKeepAliveEnabled(context))
    }
}
