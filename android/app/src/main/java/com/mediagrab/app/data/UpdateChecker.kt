package com.mediagrab.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val versionName: String,   // e.g. "2.3.0" (tag with leading 'v' stripped)
    val downloadUrl: String,   // APK asset URL (or release page as fallback)
    val releaseUrl: String,    // GitHub release page
    val notes: String,
)

/**
 * Checks GitHub Releases for a newer build and compares versions.
 *
 * TO ENABLE: create a public GitHub repo for MediaGrab, and for every release
 * upload the arm64 APK as a release asset with a tag like "v2.3.0".
 * Until OWNER is set this checker is dormant (returns null silently).
 *
 * Release flow: bump versionCode/versionName in app/build.gradle.kts ->
 * assembleRelease/Debug -> tag v<versionName> on GitHub -> attach
 * MediaGrab-arm64.apk (+ APK) -> phones get the popup on next launch.
 */
object UpdateChecker {
    private const val OWNER = "emprezito" // GitHub user/org hosting MediaGrab releases
    private const val REPO = "mediagrab"

    suspend fun check(context: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        if (OWNER.isBlank()) return@withContext null
        val conn = (URL("https://api.github.com/repos/$OWNER/$REPO/releases/latest")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "MediaGrab-Android")
            connectTimeout = 8000
            readTimeout = 8000
        }
        try {
            if (conn.responseCode !in 200..299) return@withContext null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name").trim().trimStart('v', 'V')
            if (tag.isEmpty() || !isNewer(tag, currentVersion(context))) return@withContext null
            var apkUrl = ""
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                var fallback = ""
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name").lowercase()
                    val url = a.optString("browser_download_url")
                    if (name.endsWith(".apk")) {
                        if (fallback.isEmpty()) fallback = url
                        if (name.contains("arm64")) { apkUrl = url; break }
                    }
                }
                if (apkUrl.isEmpty()) apkUrl = fallback
            }
            val html = json.optString("html_url")
            UpdateInfo(
                versionName = tag,
                downloadUrl = apkUrl.ifBlank { html },
                releaseUrl = html,
                notes = json.optString("body").take(600),
            )
        } finally {
            conn.disconnect()
        }
    }

    fun currentVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.0.0"
    } catch (e: Exception) {
        "0.0.0"
    }

    fun parseVersion(v: String): List<Int> =
        v.split('.', '-', '_').mapNotNull { part ->
            part.filter { it.isDigit() }.takeIf { it.isNotEmpty() }?.toIntOrNull()
        }

    fun isNewer(candidate: String, current: String): Boolean {
        val a = parseVersion(candidate)
        val b = parseVersion(current)
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
