package com.openvm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Privacy copy contract: every user-facing claim must stay aligned with what
 * [TelemetryManager] actually does — payloads are assembled on-device and no
 * report is ever uploaded. Links (if any) must be plain https strings.
 */
class PrivacyDisclosuresContentTest {

    private val allTexts: List<String> = listOf(
        PrivacyDisclosures.SETTINGS_DATA_SECTION,
        PrivacyDisclosures.INSTALL_ID_TITLE,
        PrivacyDisclosures.RESET_ID_TITLE,
        PrivacyDisclosures.RESET_ID_SUBTITLE,
        PrivacyDisclosures.RESET_ID_CONFIRM,
        PrivacyDisclosures.INSTALL_ID_COPIED,
        PrivacyDisclosures.DETAILS_TITLE,
        PrivacyDisclosures.DETAILS_BODY
    )

    @Test
    fun noDisclosureTextIsBlank() {
        allTexts.forEach { text ->
            assertTrue("disclosure text must not be blank", text.isNotBlank())
        }
    }

    @Test
    fun disclosuresStateThatNothingIsUploaded() {
        assertTrue(
            PrivacyDisclosures.RESET_ID_SUBTITLE.contains("does not upload")
        )
        assertTrue(
            PrivacyDisclosures.RESET_ID_CONFIRM.contains("does not store reports on a remote server")
        )
        assertTrue(
            PrivacyDisclosures.DETAILS_BODY.contains("does not upload crash reports or feedback")
        )
        assertTrue(
            PrivacyDisclosures.DETAILS_BODY.contains("Nothing is sent automatically")
        )
    }

    @Test
    fun detailsBodyMatchesTelemetryManagerEnvelopeFields() {
        // TelemetryManager.trackEvent payload keys: installation_id, app_version,
        // android_sdk, device_model (+ metadata). The disclosure must mention
        // each of them so the copy stays honest.
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("install id"))
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("Device maker and model"))
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("Android version"))
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("app version"))
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("Distro id"))
    }

    @Test
    fun detailsBodyListsCrashOnlyHardwareSnapshot() {
        // Hardware fields are attached only to crash reports, never to feedback.
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("RAM"))
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("storage"))
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("CPU"))
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("GPU"))
        assertTrue(
            "feedback must be documented as hardware-free",
            PrivacyDisclosures.DETAILS_BODY.contains("no hardware snapshot")
        )
    }

    @Test
    fun detailsBodyRulesOutSensitiveCollection() {
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("Not collected"))
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("Not sold"))
        assertTrue(PrivacyDisclosures.DETAILS_BODY.contains("Not used for ads"))
    }

    @Test
    fun disclosuresContainNoLinks() {
        // Links belong to LegalDocuments; disclosure strings must stay plain
        // text so no raw URL can drift out of sync here.
        allTexts.forEach { text ->
            assertFalse("unexpected URL in disclosure: $text", text.contains("http"))
        }
    }
}
