package com.mediagrab.app.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.mediagrab.app.data.LibraryItem
import com.mediagrab.app.data.LibraryRepository
import com.mediagrab.app.ui.formatDate
import com.mediagrab.app.ui.humanBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Library v2.2.2: indexed MediaStore query (fast) + thumbnail grid.
 * 2 columns on a phone, more on wider screens (Adaptive). Video thumbnails
 * are generated per visible cell and cached to disk; images load via Coil.
 */
@Composable
fun LibraryScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }

    val items by produceState<List<LibraryItem>?>(initialValue = null, refreshTick) {
        value = withContext(Dispatchers.IO) { LibraryRepository.query(context) }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Library", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { refreshTick++ }) { Text("Refresh") }
        }
        Text(
            when {
                items == null -> "Loading your downloads…"
                items!!.isEmpty() -> "No downloads yet."
                else -> {
                    val n = items!!.size
                    "$n file${if (n == 1) "" else "s"} in Download/MediaGrab"
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))

        when {
            items == null -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            items!!.isEmpty() -> Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Nothing here yet.\nDownload a video from Home and it will show up here with a preview.",
                    modifier = Modifier.padding(16.dp),
                )
            }
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(items!!, key = { it.uri.toString() }) { item ->
                    LibraryCell(
                        item = item,
                        onDelete = {
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) { LibraryRepository.delete(context, item) }
                                Toast.makeText(
                                    context,
                                    if (ok) "Deleted ${item.name}" else "Couldn't delete ${item.name}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                                refreshTick++
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryCell(item: LibraryItem, onDelete: () -> Unit) {
    val context = LocalContext.current
    val isVideo = item.mime.startsWith("video")
    val isImage = item.mime.startsWith("image")
    val isAudio = item.mime.startsWith("audio")

    fun open() {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(item.uri, item.mime.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "No app can open this file type", Toast.LENGTH_LONG).show()
        }
    }
    fun share() {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = item.mime.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, item.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share"))
        } catch (e: Exception) {
            Toast.makeText(context, "Share failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.6f)
                    .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { open() },
                contentAlignment = Alignment.Center,
            ) {
                when {
                    isImage -> AsyncImage(
                        model = item.uri,
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    isVideo -> VideoThumbnail(item)
                    isAudio -> Icon(
                        Icons.Filled.MusicNote,
                        contentDescription = null,
                        modifier = Modifier.padding(24.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.padding(24.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isVideo) {
                    Box(
                        Modifier
                            .align(Alignment.Center)
                            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f), RoundedCornerShape(50))
                            .padding(10.dp)
                    ) {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = "Play",
                            tint = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
            }

            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${item.site} • ${humanBytes(item.size)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    formatDate(item.modifiedMs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    IconButton(onClick = { open() }) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Play / open")
                    }
                    IconButton(onClick = { share() }) {
                        Icon(Icons.Filled.Share, contentDescription = "Share")
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete")
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoThumbnail(item: LibraryItem) {
    val context = LocalContext.current
    var bitmap by remember(item.uri) { mutableStateOf<ImageBitmap?>(null) }
    var tried by remember(item.uri) { mutableStateOf(false) }
    LaunchedEffect(item.uri) {
        val bmp = LibraryRepository.videoThumbnail(context, item)
        bitmap = bmp?.asImageBitmap()
        tried = true
    }
    val bmp = bitmap
    if (bmp != null) {
        androidx.compose.foundation.Image(
            bitmap = bmp,
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else if (!tried) {
        CircularProgressIndicator(Modifier.padding(20.dp))
    } else {
        Icon(
            Icons.Filled.PlayArrow,
            contentDescription = null,
            modifier = Modifier.padding(24.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
