package com.openvm

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app update checker (v1.13.0): compares the running [BuildConfig.VERSION_NAME]
 * against the latest GitHub release of glimmora/OpenVM and surfaces a banner
 * on the Home deck.
 *
 * Network policy:
 *  - one GET to the GitHub releases/latest API, 8s timeouts;
 *  - at most once per [CHECK_INTERVAL_MS] (cached tag + timestamp in the
 *    default prefs — no WorkManager, no background traffic);
 *  - failures are silent: the banner simply never shows.
 *
 * Parsing and version math are pure and unit-tested on the JVM.
 */
object ReleaseChecker {

    private const val TAG = "ReleaseChecker"

    /** GitHub API endpoint for the newest published release. */
    private const val API_URL = "https://api.github.com/repos/glimmora/OpenVM/releases/latest"

    /** Minimum spacing between two update checks. */
    const val CHECK_INTERVAL_MS: Long = 24L * 60 * 60 * 1000 // 24h

    /** Prefs: wall clock of the last check. */
    const val PREF_LAST_CHECK_AT = "update_check_at"

    /** Prefs: release tag seen by the last check ("v1.13.0"). */
    const val PREF_LAST_TAG = "update_check_tag"

    /** Prefs: tag the user dismissed the banner for. */
    const val PREF_DISMISSED_TAG = "update_banner_dismissed_tag"

    data class ReleaseInfo(
        val tag: String,
        val name: String,
        val htmlUrl: String,
        val apkAssetUrls: List<String>
    )

    /** "v1.13.0" / "1.13" → [1, 13, 0] / [1, 13]; junk → empty list. */
    fun parseVersionParts(version: String): List<Int> {
        val nums = version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .split(".")
        val parts = mutableListOf<Int>()
        for (chunk in nums) {
            val digits = chunk.takeWhile { it.isDigit() }
            if (digits.isEmpty()) break
            parts += digits.toInt()
        }
        return parts
    }

    /** True when [latest] is strictly newer than [current] (semver-ish). */
    fun isNewer(current: String, latest: String): Boolean {
        val a = parseVersionParts(current)
        val b = parseVersionParts(latest)
        if (a.isEmpty() || b.isEmpty()) return false
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return y > x
        }
        return false
    }

    /** True when a new check is due ([nowMs] passed the interval since the last). */
    fun shouldCheck(lastCheckAtMs: Long, nowMs: Long): Boolean =
        nowMs - lastCheckAtMs >= CHECK_INTERVAL_MS

    /** Parse the GitHub releases/latest JSON payload; null when unusable. */
    fun parseLatestRelease(json: String): ReleaseInfo? = try {
        val obj = JSONObject(json)
        val tag = obj.optString("tag_name", "").trim()
        if (tag.isEmpty()) {
            null
        } else {
            val apks = obj.optJSONArray("assets")?.let { assets ->
                (0 until assets.length()).mapNotNull { i ->
                    val a = assets.optJSONObject(i) ?: return@mapNotNull null
                    val url = a.optString("browser_download_url", "")
                    if (url.endsWith(".apk", ignoreCase = true)) url else null
                }
            } ?: emptyList()
            ReleaseInfo(
                tag = tag,
                name = obj.optString("name", "").ifBlank { tag },
                htmlUrl = obj.optString("html_url", "").ifBlank {
                    "https://github.com/glimmora/OpenVM/releases/latest"
                },
                apkAssetUrls = apks
            )
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Fetch the latest release if a check is due; returns the cached tag when
     * the interval has not elapsed, and null on any failure / no release.
     * Always records the attempt timestamp on an actual fetch.
     */
    suspend fun latestReleaseIfDue(context: Context): ReleaseInfo? = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("openvm_update_check", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!shouldCheck(prefs.getLong(PREF_LAST_CHECK_AT, 0L), now)) {
            val cachedTag = prefs.getString(PREF_LAST_TAG, null) ?: return@withContext null
            val cached = ReleaseInfo(
                tag = cachedTag,
                name = cachedTag,
                htmlUrl = "https://github.com/glimmora/OpenVM/releases/latest",
                apkAssetUrls = emptyList()
            )
            return@withContext cached
        }
        val fetched = fetchNow()
        if (fetched != null) {
            try {
                prefs.edit()
                    .putLong(PREF_LAST_CHECK_AT, now)
                    .putString(PREF_LAST_TAG, fetched.tag)
                    .apply()
            } catch (_: Exception) {
                Log.w(TAG, "cache write failed")
            }
        } else {
            // Back off on failure too — never hammer the API on every resume.
            try {
                prefs.edit().putLong(PREF_LAST_CHECK_AT, now).apply()
            } catch (_: Exception) {
            }
        }
        fetched
    }

    private fun fetchNow(): ReleaseInfo? = try {
        val conn = URL(API_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (conn.responseCode !in 200..299) {
                Log.w(TAG, "release check HTTP ${conn.responseCode}")
                return null
            }
            conn.inputStream.bufferedReader().use { reader ->
                parseLatestRelease(reader.readText())
            }
        } finally {
            conn.disconnect()
        }
    } catch (t: Throwable) {
        Log.w(TAG, "release check failed: ${t.message}")
        null
    }
}
