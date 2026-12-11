package com.openvm

import android.preference.PreferenceManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openvm.ui.onboarding.DistroPackageTips
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

/**
 * Device/emulator smoke: app launches without crashing and shows post-onboarding home UI.
 */
@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {

    private val composeRule = createAndroidComposeRule<MainActivity>()

    /** Prefs must be set before the activity rule launches MainActivity. */
    private val skipOnboardingRule = object : TestWatcher() {
        override fun starting(description: Description) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putBoolean(DistroPackageTips.PREF_ONBOARDING_COMPLETED, true)
                .commit()
        }
    }

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(skipOnboardingRule).around(composeRule)

    @Test
    fun mainActivityLaunchesAndShowsHomeChrome() {
        // Poll instead of a single idle-wait: cold compose on an emulator's
        // software renderer can still be mid-frame right after waitForIdle().
        composeRule.waitUntil(timeoutMillis = 20_000) {
            homeChromeVisible()
        }
        if (!homeChromeVisible()) {
            // Diagnostics for CI: full compose semantics tree in logcat.
            runCatching { composeRule.onRoot().printToLog("OpenVMSmoke", maxDepth = 60) }
        }
        assert(homeChromeVisible()) {
            "Expected home CTA or OpenVM chrome after launch"
        }
    }

    private fun homeChromeVisible(): Boolean =
        runCatching {
            composeRule.onNodeWithText("Create environment", substring = true).assertIsDisplayed()
        }.isSuccess ||
            runCatching {
                composeRule.onNodeWithText("Add environment", substring = true).assertIsDisplayed()
            }.isSuccess ||
            runCatching {
                composeRule.onNodeWithText("OpenVM", substring = true).assertExists()
            }.isSuccess
}
