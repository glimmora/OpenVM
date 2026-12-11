package com.openvm

import android.preference.PreferenceManager
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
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
        // waitUntil throws on timeout — catch it so the diagnostics below run.
        runCatching {
            composeRule.waitUntil(timeoutMillis = 20_000) { homeChromeVisible() }
        }
        if (!homeChromeVisible()) {
            // Diagnostics for CI: how many nodes contain each candidate string.
            for (needle in listOf(
                "Create environment", "Add environment", "OpenVM", "New environment",
                "Linux on your phone", "Welcome", "Setup", "Continue"
            )) {
                val n = runCatching {
                    composeRule.onAllNodesWithText(needle, substring = true)
                        .fetchSemanticsNodes().size
                }.getOrDefault(-1)
                Log.d("OpenVMSmoke", "semantics nodes containing \"$needle\": $n")
            }
            composeRule.runOnIdle { dumpViews(composeRule.activity.window.decorView, 0) }
        }
        assert(homeChromeVisible()) {
            "Expected home CTA or OpenVM chrome after launch"
        }
    }

    private fun homeChromeVisible(): Boolean =
        runCatching {
            composeRule.onNodeWithText("Create environment", substring = true)
                .performScrollTo().assertIsDisplayed()
        }.isSuccess ||
            runCatching {
                composeRule.onNodeWithText("Add environment", substring = true)
                    .performScrollTo().assertIsDisplayed()
            }.isSuccess ||
            runCatching {
                composeRule.onNodeWithText("OpenVM", substring = true).assertExists()
            }.isSuccess

    private fun dumpViews(view: View, depth: Int) {
        val text = (view as? TextView)?.text?.toString().orEmpty()
        Log.d("OpenVMSmokeViews", buildString {
            repeat(depth) { append("  ") }
            append(view.javaClass.simpleName)
            if (text.isNotBlank()) append(" [").append(text.take(60)).append(']')
        })
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                dumpViews(view.getChildAt(i), depth + 1)
            }
        }
    }
}
