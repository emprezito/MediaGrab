package com.mediagrab.app.ui

import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import com.mediagrab.app.R
import java.util.Locale

data class PlatformInfo(
    val label: String,
    @DrawableRes val iconRes: Int?,
    val color: Color,
)

/**
 * Auto-detects the hosting platform from a URL's host. Brand glyphs are
 * Simple Icons (CC0) vectors in res/drawable/ic_brand_*.xml.
 */
fun detectPlatform(rawUrl: String): PlatformInfo {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return PlatformInfo("Web link", null, Color.Gray)
    val normalized = if (trimmed.contains("://")) trimmed else "https://$trimmed"
    val host = try {
        Uri.parse(normalized).host?.lowercase(Locale.US) ?: ""
    } catch (e: Exception) {
        ""
    }
    fun matches(vararg domains: String) = domains.any { d -> host == d || host.endsWith(".$d") }
    return when {
        matches("youtube.com", "youtu.be", "youtube-nocookie.com", "music.youtube.com") ->
            PlatformInfo("YouTube", R.drawable.ic_brand_youtube, Color(0xFFFF0000))
        matches("tiktok.com") ->
            PlatformInfo("TikTok", R.drawable.ic_brand_tiktok, Color(0xFF111111))
        matches("instagram.com") ->
            PlatformInfo("Instagram", R.drawable.ic_brand_instagram, Color(0xFFE1306C))
        matches("x.com", "twitter.com") ->
            PlatformInfo("X", R.drawable.ic_brand_x, Color(0xFF111111))
        matches("facebook.com", "fb.com", "fb.watch") ->
            PlatformInfo("Facebook", R.drawable.ic_brand_facebook, Color(0xFF1877F2))
        matches("reddit.com") ->
            PlatformInfo("Reddit", R.drawable.ic_brand_reddit, Color(0xFFFF4500))
        matches("vimeo.com") ->
            PlatformInfo("Vimeo", R.drawable.ic_brand_vimeo, Color(0xFF0097B3))
        matches("twitch.tv") ->
            PlatformInfo("Twitch", R.drawable.ic_brand_twitch, Color(0xFF9146FF))
        host.isNotBlank() -> PlatformInfo("Web link", null, Color.Gray)
        else -> PlatformInfo("Web link", null, Color.Gray)
    }
}

fun normalizeUrl(raw: String): String {
    val t = raw.trim()
    return if (t.contains("://")) t else "https://$t"
}

fun isPlausibleUrl(raw: String): Boolean {
    val t = raw.trim()
    if (t.isEmpty() || t.contains(' ') || t.contains('\n')) return false
    val host = normalizeUrl(t).substringAfter("://").substringBefore("/")
    return host.contains('.') && host.length >= 4 && !host.startsWith(".") && !host.endsWith(".")
}
