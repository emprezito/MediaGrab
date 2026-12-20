package com.mediagrab.app.data

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

data class LibraryItem(
    val uri: Uri,
    val name: String,
    val size: Long,
    val modifiedMs: Long,
    val mime: String,
    val site: String,
    val path: String?,
)

/**
 * Fast library listing via the MediaStore index (a database query) instead of
 * recursively walking the folder on external storage, which was the slow path.
 * Video thumbnails are frame-grabs cached as JPEGs in cacheDir/thumbs.
 */
object LibraryRepository {

    private val COLLECTIONS: List<Uri> = listOf(
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
    )

    fun query(context: Context): List<LibraryItem> {
        // Note: no scanDirectory() public API - app downloads are indexed per-file
        // at download time (see DownloadManager), and the system indexes the rest.
        if (Build.VERSION.SDK_INT < 29) return queryFilesystem(context)

        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATA,
        )
        val out = mutableListOf<LibraryItem>()
        for (collection in COLLECTIONS) {
            try {
                context.contentResolver.query(
                    collection, projection,
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                    arrayOf("Download/MediaGrab/%"),
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val modIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val addedIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                    val relIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    val mimeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                    val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameIdx) ?: continue
                        if (name.endsWith(".part")) continue
                        val rel = if (relIdx >= 0) cursor.getString(relIdx) ?: "" else ""
                        val rest = rel.removePrefix("Download/MediaGrab/")
                        val site = rest.substringBefore("/").ifBlank { "Files" }
                        out += LibraryItem(
                            uri = ContentUris.withAppendedId(collection, cursor.getLong(idIdx)),
                            name = name,
                            size = cursor.getLong(sizeIdx),
                            // DATE_ADDED = when the file first appeared (download time);
                            // DATE_MODIFIED can be 0 or stale for app-written files.
                            modifiedMs = maxOf(
                                cursor.getLong(modIdx),
                                if (addedIdx >= 0) cursor.getLong(addedIdx) else 0L,
                            ) * 1000,
                            mime = cursor.getString(mimeIdx) ?: "*/*",
                            site = site,
                            path = if (dataIdx >= 0) cursor.getString(dataIdx) else null,
                        )
                    }
                }
            } catch (e: Exception) {
                // Skip a failing collection; the others still populate the grid.
            }
        }
        return out.sortedByDescending { it.modifiedMs }
    }

    /** Pre-API29 fallback (rare devices): direct folder walk, as before but single-stat sort. */
    private fun queryFilesystem(context: Context): List<LibraryItem> {
        val dir = DownloadRepository.downloadDir(context)
        if (!dir.exists()) return emptyList()
        val exts = setOf(
            "mp4", "mkv", "webm", "mov", "3gp", "avi",
            "mp3", "m4a", "wav", "opus", "aac", "ogg", "flac",
            "jpg", "jpeg", "png", "gif", "webp",
        )
        data class Row(val file: File, val modified: Long)
        return dir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase(Locale.US) in exts && !it.name.endsWith(".part") }
            .map { Row(it, it.lastModified()) }
            .sortedByDescending { it.modified }
            .map { row ->
                val rel = row.file.relativeTo(dir)
                val site = if (rel.path.contains(File.separator)) rel.path.substringBefore(File.separator) else "Files"
                LibraryItem(
                    uri = Uri.fromFile(row.file),
                    name = row.file.name,
                    size = row.file.length(),
                    modifiedMs = row.modified,
                    mime = mimeForName(row.file.name),
                    site = site,
                    path = row.file.absolutePath,
                )
            }
            .toList()
    }

    fun mimeForName(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
        "mp4", "mkv", "webm", "mov", "3gp", "avi" -> "video/*"
        "mp3", "m4a", "wav", "opus", "aac", "ogg", "flac" -> "audio/*"
        "jpg", "jpeg", "png", "gif", "webp" -> "image/*"
        else -> "*/*"
    }

    fun delete(context: Context, item: LibraryItem): Boolean {
        try {
            if (context.contentResolver.delete(item.uri, null, null) > 0) return true
        } catch (e: Exception) { }
        val path = item.path ?: return false
        return try { File(path).delete() } catch (e: Exception) { false }
    }

    /**
     * Returns a small bitmap for [uri]: reads the JPEG cache if present, else
     * grabs a frame at ~1s (saving it to the cache). Null -> caller shows a placeholder.
     * Runs on IO; callers should only invoke this for on-screen grid cells.
     */
    suspend fun videoThumbnail(context: Context, item: LibraryItem): Bitmap? =
        withContext(Dispatchers.IO) {
            val cacheDir = File(context.cacheDir, "thumbs").apply { mkdirs() }
            val safe = item.name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
            val cacheFile = File(cacheDir, "${item.name.hashCode()}-$safe.jpg")
            if (cacheFile.isFile && cacheFile.length() > 0) {
                BitmapFactory.decodeFile(cacheFile.absolutePath)?.let { return@withContext it }
            }
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, item.uri)
                val frame: Bitmap? = when {
                    Build.VERSION.SDK_INT >= 31 ->
                        retriever.getScaledFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
                            ?: retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
                    Build.VERSION.SDK_INT >= 30 -> {
                        // BitmapParams (API 30) only sets pixel config, not size - grab then scale.
                        val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: retriever.getFrameAtTime()
                        raw?.let { Bitmap.createScaledBitmap(it, 480, 270, true) }
                    }
                    else -> {
                        val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: retriever.getFrameAtTime()
                        raw?.let { Bitmap.createScaledBitmap(it, 480, 270, true) }
                    }
                }
                if (frame != null) {
                    try {
                        FileOutputStream(cacheFile).use { out ->
                            frame.compress(Bitmap.CompressFormat.JPEG, 80, out)
                        }
                    } catch (e: Exception) { }
                }
                frame
            } catch (e: Exception) {
                null
            } finally {
                try { retriever.release() } catch (e: Exception) { }
            }
        }
}
