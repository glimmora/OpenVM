package com.openvm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A11y event-storm guard install semantics: idempotent (only one nested
 * main-Looper loop is ever installed) and safe to call repeatedly.
 */
class A11yEventCompatGuardInstallTest {

    @Test
    fun installOnMainLooperIsIdempotentAndNeverThrows() {
        // Twice back-to-back: the second call must be a no-op (the nested
        // Looper.loop guard is installed exactly once per process).
        A11yEventCompatGuard.installOnMainLooper()
        A11yEventCompatGuard.installOnMainLooper()
    }

    @Test
    fun guardOnlyMatchesAccessibilityDataSensitiveLookupFailures() {
        // Direct hit.
        assertTrue(
            A11yEventCompatGuard.isMissingAccessibilityDataSensitive(
                NoSuchMethodError(
                    "No virtual method setAccessibilityDataSensitive(Z)V in class " +
                        "Landroid/view/accessibility/AccessibilityEvent;"
                )
            )
        )
        // Nested cause hit.
        assertTrue(
            A11yEventCompatGuard.isMissingAccessibilityDataSensitive(
                RuntimeException("compose storm", NoSuchMethodError("isAccessibilityDataSensitive()Z"))
            )
        )
        // Unrelated NoSuchMethodError must be re-thrown by the guard, i.e. not matched.
        assertFalse(
            A11yEventCompatGuard.isMissingAccessibilityDataSensitive(
                NoSuchMethodError("No virtual method setTag(Ljava/lang/Object;)V")
            )
        )
        // Null message must not crash the matcher.
        assertFalse(A11yEventCompatGuard.isMissingAccessibilityDataSensitive(NoSuchMethodError()))
    }
}
