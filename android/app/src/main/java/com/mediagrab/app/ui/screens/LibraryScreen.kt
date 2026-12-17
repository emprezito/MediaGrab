package com.mediagrab.app.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.mediagrab.app.data.DownloadRepository
import com.mediagrab.app.ui.formatDate
import com.mediagrab.app.ui.humanBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class LibraryFile(val file: File, val site: String)

private fun mimeFor(file: File): String = when (file.extension.lowercase(Locale.US)) {
    "mp4", "mkv", "webm", "mov", "3gp" -> "video/*"
    "mp3", "m4a", "wav", "opus", "aac", "ogg" -> "audio/*"
    "jpg", "jpeg", "png", "gif", "webp" -> "image/*"
    else -> "*/*"
}

private val MEDIA_EXTS = setOf(
    "mp4", "mkv", "webm", "mov", "3gp", "avi",
    "mp3", "m4a", "wav", "opus", "aac", "ogg", "flac",
    "jpg", "jpeg", "png", "gif", "webp",
)

@Composable
fun LibraryScreen() {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }

    val files by produceState<List<LibraryFile>?>(initialValue = null, refreshTick) {
        value = withContext(Dispatchers.IO) {
            val dir = DownloadRepository.downloadDir(context)
            if (!dir.exists()) emptyList()
            else dir.walkTopDown()
                .filter { it.isFile && it.extension.lowercase(Locale.US) in MEDIA_EXTS && !it.name.endsWith(".part") }
                .map { f ->
                    val rel = f.relativeTo(dir)
                    val site = if (rel.path.contains(File.separator)) rel.path.substringBefore(File.separator) else "Files"
                    LibraryFile(f, site)
                }
                .sortedByDescending { it.file.lastModified() }
                .toList()
        }
    }

    fun uriFor(file: File) = FileProvider.getUriForFile(
        context, "${context.packageName}.fileprovider", file
    )

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Library", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { refreshTick++ }) { Text("Refresh") }
        }
        Text(
            "Download/MediaGrab — everything you downloaded, newest first.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))

        when {
            files == null -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            files!!.isEmpty() -> Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "No downloads yet.\nFiles you download will appear here (they also live in your Files app under Downloads/MediaGrab).",
                    modifier = Modifier.padding(16.dp),
                )
            }
            else -> LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(files!!, key = { it.file.absolutePath }) { entry ->
                    val f = entry.file
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text(
                                    f.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                SuggestionChip(onClick = {}, label = { Text(entry.site) })
                            }
                            Text(
                                "${humanBytes(f.length())} • ${formatDate(f.lastModified())}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                IconButton(onClick = {
                                    try {
                                        val intent = Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(uriFor(f), mimeFor(f))
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(intent)
                                    } catch (e: Exception) {
                                        Toast.makeText(context, "No app can open this file type", Toast.LENGTH_LONG).show()
                                    }
                                }) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play / open")
                                }
                                IconButton(onClick = {
                                    try {
                                        val intent = Intent(Intent.ACTION_SEND).apply {
                                            type = mimeFor(f)
                                            putExtra(Intent.EXTRA_STREAM, uriFor(f))
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(intent, "Share"))
                                    } catch (e: Exception) {
                                        Toast.makeText(context, "Share failed: ${e.message}", Toast.LENGTH_LONG).show()
                                    }
                                }) {
                                    Icon(Icons.Filled.Share, contentDescription = "Share")
                                }
                                IconButton(onClick = {
                                    Thread {
                                        val ok = try { f.delete() } catch (e: Exception) { false }
                                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                                            Toast.makeText(
                                                context,
                                                if (ok) "Deleted ${f.name}" else "Could not delete ${f.name}",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                            refreshTick++
                                        }
                                    }.start()
                                }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Delete")
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }
    }
}
