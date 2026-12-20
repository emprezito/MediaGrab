package com.mediagrab.app.data

import android.content.Context
import android.os.Environment
import com.mediagrab.app.Accounts
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

enum class DownloadMode(val label: String) {
    AUTO("Auto - best video"),
    MP4("Video - MP4"),
    MP3("Audio - MP3")
}

data class FormatOption(
    val selector: String,
    val label: String,
    val ext: String,
    val width: Int,
    val height: Int,
    val fileSizeApprox: Long,
    val vcodec: String,
    val acodec: String,
)

data class MediaInfo(
    val id: String,
    val title: String,
    val uploader: String?,
    val thumbnail: String?,
    val durationSec: Int,
    val webpageUrl: String?,
    val formats: List<FormatOption>,
)

/**
 * Thin wrapper around the youtubedl-android library (bundled Python + yt-dlp
 * + ffmpeg + QuickJS). All blocking library calls run on Dispatchers.IO.
 * This is the Android twin of mediagrab.py's _download_video().
 */
object DownloadRepository {

    const val PROCESS_ID = "mediagrab-download"

    fun downloadDir(context: Context): File {
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return File(base, "MediaGrab").apply { if (!exists()) mkdirs() }
    }

    /** Saved site session beats imported generic cookies.txt (desktop precedence). */
    fun cookieFileFor(context: Context, url: String): File? {
        val site = Accounts.accountForUrl(url)
        if (site != null && Accounts.hasSession(context, site.key)) {
            return Accounts.sessionFile(context, site.key)
        }
        val generic = Accounts.genericCookieFile(context)
        return if (generic.isFile) generic else null
    }

    suspend fun init(context: Context) = withContext(Dispatchers.IO) {
        YoutubeDL.getInstance().init(context)
        FFmpeg.getInstance().init(context)
    }

    fun version(context: Context): String {
        val v: String? = try { YoutubeDL.getInstance().versionName(context) } catch (e: Exception) { null }
        return v ?: "?"
    }

    suspend fun updateEngine(context: Context): String = withContext(Dispatchers.IO) {
        val status = YoutubeDL.getInstance()
            .updateYoutubeDL(context, YoutubeDL.UpdateChannel._STABLE)
        "yt-dlp updated: $status (v${version(context)})"
    }

    fun cancel() {
        try { YoutubeDL.getInstance().destroyProcessById(PROCESS_ID) } catch (e: Exception) { }
    }

    private fun buildRequest(
        context: Context,
        url: String,
        mode: DownloadMode,
        playlist: Boolean,
        formatSelectorOverride: String?,
        output: Boolean,
        referer: String? = null,
    ): YoutubeDLRequest {
        val request = YoutubeDLRequest(url)
        request.addOption("--no-mtime")
        if (!playlist) request.addOption("--no-playlist")
        // Info-only requests (preview) must not fail on image posts that expose no video formats.
        if (!output) request.addOption("--ignore-no-formats-error")
        if (!referer.isNullOrBlank()) request.addOption("--referer", referer.trim())
        if (output) {
            val dir = downloadDir(context)
            request.addOption("-o", dir.absolutePath + "/%(extractor_key)s/%(title).120B [%(id)s].%(ext)s")
        }
        val selector = formatSelectorOverride ?: defaultSelector(mode)
        request.addOption("-f", selector)
        if (mode == DownloadMode.MP4) {
            request.addOption("--merge-output-format", "mp4")
        } else if (formatSelectorOverride != null && selector.contains("+")) {
            request.addOption("--merge-output-format", "mp4/mkv")
        } else if (formatSelectorOverride == null && mode == DownloadMode.AUTO) {
            request.addOption("--merge-output-format", "mp4/mkv")
        }
        if (mode == DownloadMode.MP3) {
            request.addOption("-x")
            request.addOption("--audio-format", "mp3")
            request.addOption("--audio-quality", "192K")
        }
        request.addOption("--retries", "5")
        request.addOption("--fragment-retries", "5")
        cookieFileFor(context, url)?.let { request.addOption("--cookies", it.absolutePath) }
        return request
    }

    /** scheme://host/ - a safe default Referer for anti-hotlink servers. */
    private fun originOf(url: String): String? = try {
        val u = java.net.URI(url)
        if (!u.host.isNullOrEmpty()) "${u.scheme ?: "https"}://${u.host}/" else null
    } catch (e: Exception) {
        null
    }

    private fun defaultSelector(mode: DownloadMode): String = when (mode) {
        DownloadMode.MP3 -> "ba/b"
        DownloadMode.MP4 -> "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b"
        DownloadMode.AUTO -> "bv*+ba/b"
    }

    suspend fun fetchInfo(context: Context, url: String, referer: String? = null): MediaInfo =
        withContext(Dispatchers.IO) {
            val request = buildRequest(context, url, DownloadMode.AUTO, playlist = false,
                formatSelectorOverride = null, output = false, referer = referer)
            val info = try {
                YoutubeDL.getInstance().getInfo(request)
            } catch (e: Exception) {
                val origin = if (referer.isNullOrBlank()) originOf(url) else null
                if (origin == null) throw e
                YoutubeDL.getInstance().getInfo(
                    buildRequest(context, url, DownloadMode.AUTO, playlist = false,
                        formatSelectorOverride = null, output = false, referer = origin)
                )
            }
            val formats = (info.formats ?: emptyList()).map { f ->
                FormatOption(
                    selector = f.formatId ?: "",
                    label = listOfNotNull(
                        if (f.height > 0) "${f.height}p" else null,
                        f.formatNote?.takeIf { it.isNotBlank() },
                        if (f.fps > 0) "${f.fps}fps" else null,
                        f.ext?.takeIf { it.isNotBlank() },
                    ).joinToString(" ").ifBlank { f.formatId ?: "format" },
                    ext = f.ext ?: "",
                    width = f.width,
                    height = f.height,
                    fileSizeApprox = if (f.fileSizeApproximate > 0) f.fileSizeApproximate else f.fileSize,
                    vcodec = f.vcodec ?: "",
                    acodec = f.acodec ?: "",
                )
            }
            MediaInfo(
                id = info.id ?: "",
                title = info.title?.takeIf { it.isNotBlank() } ?: url,
                uploader = info.uploader?.takeIf { it.isNotBlank() },
                thumbnail = info.thumbnail?.takeIf { it.isNotBlank() },
                durationSec = info.duration,
                webpageUrl = info.webpageUrl,
                formats = formats,
            )
        }

    /**
     * Curated, human-only format choices derived from a fetched MediaInfo:
     * top video resolutions (audio merged automatically when the format is
     * video-only) and the top audio-only formats. The first entry ("Best
     * quality") is handled by the caller passing a null override.
     */
    fun curatedSelectors(info: MediaInfo): List<Pair<String, String>> {
        val raw = info.formats.filter { it.selector.isNotBlank() }
        // Image-only formats have neither video nor audio codec (Instagram photos etc.)
        val isImage: (FormatOption) -> Boolean = { f ->
            f.vcodec == "none" && f.acodec == "none" && f.height == 0
        }
        val video = raw.filter { it.height > 0 && !isImage(it) }
            .sortedWith(compareByDescending<FormatOption> { it.height }
                .thenByDescending { it.fileSizeApprox })
            .distinctBy { it.height to it.ext }
            .take(6)
            .map { f ->
                // Video-only streams (acodec="none") need an audio partner merged in.
                val sel = if (f.acodec == "none") "${f.selector}+ba/b" else f.selector
                f.label to sel
            }
        val audio = raw.filter { it.height == 0 && !isImage(it) && it.acodec != "none" }
            .sortedByDescending { it.fileSizeApprox }
            .take(2)
            .map { f -> "Audio: ${f.label}" to f.selector }
        val images = raw.filter(isImage)
            .take(4)
            .map { f -> "Image ${f.label}" to f.selector }
        return (video + audio + images).distinctBy { it.second }
    }

    suspend fun download(
        context: Context,
        url: String,
        mode: DownloadMode,
        playlist: Boolean,
        formatSelectorOverride: String?,
        referer: String? = null,
        onProgress: (Float?, String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        fun attempt(ref: String?, override: String?): String? {
            val request = buildRequest(context, url, mode, playlist, override, output = true, referer = ref)
            return YoutubeDL.getInstance().execute(request, PROCESS_ID) { progress, _, line ->
                onProgress(progress, line ?: "")
            }?.out
        }
        var lastError: Exception? = null
        // 1) exactly as requested
        try {
            return@withContext attempt(referer, formatSelectorOverride) ?: ""
        } catch (e: Exception) { lastError = e }
        // 2) anti-hotlink servers often accept the stream's own origin as Referer
        val origin = if (referer.isNullOrBlank()) originOf(url) else null
        if (origin != null) {
            try {
                return@withContext attempt(origin, formatSelectorOverride) ?: ""
            } catch (e: Exception) { lastError = e }
        }
        // 3) image-only posts: no video/audio format exists, so grab every format
        if (formatSelectorOverride != "all") {
            try {
                return@withContext attempt(referer ?: origin, "all") ?: ""
            } catch (e: Exception) { lastError = e }
        }
        throw lastError ?: IllegalStateException("Download failed")
    }
}
