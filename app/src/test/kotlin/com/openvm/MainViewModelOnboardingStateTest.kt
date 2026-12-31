package com.openvm

import android.app.Application
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.openvm.ui.onboarding.DistroPackageTips
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * First-run onboarding handoff: the flag is read from prefs in ViewModel init
 * so the first Compose frame never flashes Home, and completing onboarding
 * persists across process restarts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MainViewModelOnboardingStateTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(app).edit().clear().commit()
    }

    @Test
    fun freshInstallShowsOnboarding() {
        val viewModel = MainViewModel(app)
        assertTrue(viewModel.showOnboardingState)
    }

    @Test
    fun completedOnboardingIsNotShownAgain() {
        PreferenceManager.getDefaultSharedPreferences(app)
            .edit()
            .putBoolean(DistroPackageTips.PREF_ONBOARDING_COMPLETED, true)
            .commit()
        val viewModel = MainViewModel(app)
        assertFalse(viewModel.showOnboardingState)
    }

    @Test
    fun completingOnboardingThroughTheMainScreenFlagHidesItOnRecreate() {
        // MainScreen.completeOnboarding() writes exactly this preference.
        val first = MainViewModel(app)
        assertTrue(first.showOnboardingState)
        PreferenceManager.getDefaultSharedPreferences(app)
            .edit()
            .putBoolean(DistroPackageTips.PREF_ONBOARDING_COMPLETED, true)
            .apply()
        first.showOnboardingState = false

        // Simulates process death + recreate: a fresh ViewModel over the same prefs.
        val second = MainViewModel(app)
        assertFalse(second.showOnboardingState)
    }
}
