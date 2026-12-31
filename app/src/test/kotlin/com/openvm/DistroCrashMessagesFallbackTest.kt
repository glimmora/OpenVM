package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DistroCrashMessages completeness: messages are exit-code keyed and take any
 * distro label; unknown labels still produce copy, null labels omit the
 * parenthetical, and non-OOM exit codes (0/negative/large) use the generic
 * branch without claiming memory pressure.
 */
class DistroCrashMessagesFallbackTest {

    private val distroLabels = listOf(
        "Debian XFCE", "Ubuntu MATE", "Arch Linux XFCE", "Alpine", "Fedora",
        "openSUSE", "Void Linux", "Artix", "Manjaro", "Kali",
        "Some Unknown Distro"
    )

    @Test
    fun everyDistroLabelGetsAnExplanationWithSuggestions() {
        for (exit in listOf(137, 139, 1, 42)) {
            for (label in distroLabels) {
                val explanation = DistroCrashMessages.explanationForExit(exit, label)
                assertTrue("exit $exit / $label missing label", explanation.contains(label))
                assertTrue("exit $exit / $label missing suggestions", explanation.contains(DistroCrashMessages.SUGGESTIONS))
                assertTrue(explanation.isNotEmpty())
            }
        }
    }

    @Test
    fun nullDistroLabelHasNoParentheticalSuffixAndBlankBehavesLikeNull() {
        val withLabel = DistroCrashMessages.explanationForExit(137, "Debian XFCE")
        assertTrue(withLabel.contains("(Debian XFCE)"))
        val withNull = DistroCrashMessages.explanationForExit(137, null)
        assertFalse("null label must not leave an empty parenthetical", withNull.contains("()"))
        // A blank label behaves exactly like null.
        assertEquals(withNull, DistroCrashMessages.explanationForExit(137, "  "))
        assertTrue(DistroCrashMessages.explanationForExit(139, "  ").contains("139"))
    }

    @Test
    fun genericExitsNeverBlameMemoryExplicitly() {
        for (exit in listOf(1, 2, 42, 255)) {
            val toast = DistroCrashMessages.toastForExit(exit)
            assertFalse("exit $exit toast must not claim low memory", toast.contains("memory", ignoreCase = true))
            assertFalse(toast.contains("OpenVM stopped", ignoreCase = true))
        }
    }

    @Test
    fun zeroAndNegativeExitsUseTheGenericBranch() {
        assertEquals(
            DistroCrashMessages.toastForExit(0),
            DistroCrashMessages.toastForExit(-1)
        )
        // Negative exit codes are not printed as "(exit -9)" in the summary.
        val summary = DistroCrashMessages.summaryForExit(-9, appInForeground = false)
        assertFalse(summary.contains("exit -9"))
        assertTrue(summary.contains("background"))
    }

    @Test
    fun lowRamOnlyChanges137And139Toasts() {
        val low137 = DistroCrashMessages.toastForExit(137, lowRam = true)
        val high137 = DistroCrashMessages.toastForExit(137, lowRam = false)
        assertTrue(low137.contains("memory", ignoreCase = true))
        assertFalse(high137.contains("memory", ignoreCase = true))
        // Non-OOM exits ignore the lowRam hint entirely.
        assertEquals(
            DistroCrashMessages.toastForExit(7, lowRam = true),
            DistroCrashMessages.toastForExit(7, lowRam = false)
        )
    }

    @Test
    fun summariesAlwaysStateNoAutoRecovery() {
        for (exit in listOf(137, 139, 3)) {
            for (fg in listOf(true, false)) {
                assertTrue(
                    DistroCrashMessages.summaryForExit(exit, fg).contains("No auto-recovery")
                )
            }
        }
    }
}
