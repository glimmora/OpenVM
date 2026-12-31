package com.openvm

import com.openvm.ui.onboarding.OnboardingPermissionCopy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Storage-model permission trim (SAF-only): the manifest no longer declares
 * boot-completed or any legacy external-storage permission, and the
 * onboarding permissions page no longer has a storage card. Follows the
 * source-text convention of NetworkSecurityAndCatalogSecurityTest.
 */
class ManifestPermissionTrimTest {

    /** Module dir when Gradle runs tests, repo root when run from a console. */
    private fun appFile(path: String): File {
        val moduleRelative = File(path)
        val repoRelative = File("app/$path")
        return if (moduleRelative.exists()) moduleRelative else repoRelative
    }

    private fun manifestText(): String = appFile("src/main/AndroidManifest.xml").readText()

    @Test
    fun removedPermissionsAreGoneFromTheManifest() {
        val xml = manifestText()
        for (removed in listOf(
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.MANAGE_EXTERNAL_STORAGE"
        )) {
            assertFalse("$removed must stay removed", xml.contains(removed))
        }
    }

    @Test
    fun requiredPermissionsRemainDeclared() {
        val xml = manifestText()
        for (kept in listOf(
            "android.permission.INTERNET",
            "android.permission.VIBRATE",
            "android.permission.WAKE_LOCK",
            "android.permission.ACCESS_WIFI_STATE",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"
        )) {
            assertTrue(
                "$kept must stay declared",
                xml.contains("<uses-permission android:name=\"$kept\"")
            )
        }
    }

    @Test
    fun onboardingPermissionsPageHasNoStorageCardAnymore() {
        val source = appFile("src/main/kotlin/com/openvm/ui/onboarding/OnboardingPermissions.kt")
            .readText()
        for (removed in listOf(
            "READ_EXTERNAL_STORAGE",
            "WRITE_EXTERNAL_STORAGE",
            "MANAGE_EXTERNAL_STORAGE"
        )) {
            assertFalse("onboarding must not mention $removed", source.contains(removed))
        }
        // SAF model: the legacy storage flag is hard-wired off
        assertTrue(source.contains("storageGranted = false"))
        // the notifications card stays
        assertTrue(source.contains(OnboardingPermissionCopy.NOTIF_TITLE))
    }
}
