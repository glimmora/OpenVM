package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GitHub release checker (v1.13.0): version math, interval gating and
 * releases/latest JSON parsing are pure and JVM-tested.
 */
class ReleaseCheckerTest {

    @Test
    fun versionPartsParsePlainAndVPrefixed() {
        assertEquals(listOf(1, 13, 0), ReleaseChecker.parseVersionParts("v1.13.0"))
        assertEquals(listOf(1, 13, 0), ReleaseChecker.parseVersionParts("1.13.0"))
        assertEquals(listOf(1, 13), ReleaseChecker.parseVersionParts("1.13"))
        assertEquals(listOf(2, 0, 0), ReleaseChecker.parseVersionParts("v2.0.0"))
    }

    @Test
    fun versionPartsRejectJunk() {
        assertTrue(ReleaseChecker.parseVersionParts("").isEmpty())
        assertTrue(ReleaseChecker.parseVersionParts("latest").isEmpty())
        // stops at the first non-numeric chunk
        assertEquals(listOf(1), ReleaseChecker.parseVersionParts("1.x.2"))
    }

    @Test
    fun newerComparesPerPartNotLexicographically() {
        assertTrue(ReleaseChecker.isNewer("1.12.0", "v1.13.0"))
        assertTrue(ReleaseChecker.isNewer("1.9.0", "1.10.0")) // 10 > 9 numerically
        assertTrue(ReleaseChecker.isNewer("1.13.0", "2.0.0"))
        assertTrue(ReleaseChecker.isNewer("1.13", "1.13.1")) // missing part = 0
    }

    @Test
    fun equalOrOlderIsNotNewer() {
        assertFalse(ReleaseChecker.isNewer("1.13.0", "v1.13.0"))
        assertFalse(ReleaseChecker.isNewer("1.13.1", "1.13.0"))
        assertFalse(ReleaseChecker.isNewer("2.0.0", "v1.99.99"))
    }

    @Test
    fun unparseableVersionsNeverReportNewer() {
        assertFalse(ReleaseChecker.isNewer("1.13.0", ""))
        assertFalse(ReleaseChecker.isNewer("", "9.9.9"))
        assertFalse(ReleaseChecker.isNewer("", ""))
    }

    @Test
    fun checkIntervalGating() {
        val interval = ReleaseChecker.CHECK_INTERVAL_MS
        assertTrue(ReleaseChecker.shouldCheck(0L, interval)) // never checked
        assertTrue(ReleaseChecker.shouldCheck(1000L, 1000L + interval))
        assertFalse(ReleaseChecker.shouldCheck(1000L, 1000L + interval - 1))
        // Clock far in the future still just says "due".
        assertTrue(ReleaseChecker.shouldCheck(1000L, Long.MAX_VALUE / 2))
    }

    @Test
    fun parseLatestReleaseReadsTagUrlAndApkAssets() {
        val json = """
        {
          "tag_name": "v1.14.0",
          "name": "1.14.0 — search, services panel",
          "html_url": "https://github.com/glimmora/OpenVM/releases/tag/v1.14.0",
          "assets": [
            {"name": "OpenVM-v1.14.0-arm64-v8a.apk",
             "browser_download_url": "https://example.com/OpenVM-v1.14.0-arm64-v8a.apk"},
            {"name": "OpenVM-v1.14.0-universal.apk",
             "browser_download_url": "https://example.com/OpenVM-v1.14.0-universal.apk"},
            {"name": "checksums.txt",
             "browser_download_url": "https://example.com/checksums.txt"}
          ]
        }
        """.trimIndent()
        val info = ReleaseChecker.parseLatestRelease(json)
        assertNotNull(info)
        assertEquals("v1.14.0", info!!.tag)
        assertEquals("1.14.0 — search, services panel", info.name)
        assertEquals(2, info.apkAssetUrls.size)
        assertTrue(info.apkAssetUrls.all { it.endsWith(".apk") })
        assertTrue(info.htmlUrl.contains("releases/tag/v1.14.0"))
    }

    @Test
    fun parseLatestReleaseToleratesMissingFields() {
        // No assets array at all.
        val minimal = """{"tag_name": "v1.14.1"}"""
        val info = ReleaseChecker.parseLatestRelease(minimal)
        assertNotNull(info)
        assertEquals("v1.14.1", info!!.tag)
        assertTrue(info.apkAssetUrls.isEmpty())
        // html_url fallback points at the releases page.
        assertTrue(info.htmlUrl.contains("glimmora/OpenVM/releases"))
    }

    @Test
    fun parseLatestReleaseRejectsEmptyTagAndBrokenJson() {
        assertNull(ReleaseChecker.parseLatestRelease("""{"name": "no tag here"}"""))
        assertNull(ReleaseChecker.parseLatestRelease("""{"tag_name": ""}"""))
        assertNull(ReleaseChecker.parseLatestRelease("not json at all"))
        assertNull(ReleaseChecker.parseLatestRelease(""))
    }
}
