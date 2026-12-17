package com.mediagrab.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.mediagrab.app.data.DownloadItem
import com.mediagrab.app.data.DownloadState
import com.mediagrab.app.ui.DownloadViewModel
import com.mediagrab.app.ui.detectPlatform
import com.mediagrab.app.ui.formatDate

/**
 * Consumer-clean Downloads (v2.1): only the file, its progress, and actions.
 * No engine logs, no technical status lines - those stay in the background.
 */
@Composable
fun DownloadsScreen(viewModel: DownloadViewModel, onOpenLibrary: () -> Unit) {
    val items by viewModel.items.collectAsState()
    val hasFinished = items.any {
        it.state == DownloadState.DONE || it.state == DownloadState.FAILED || it.state == DownloadState.CANCELLED
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Downloads", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            if (hasFinished) {
                TextButton(onClick = { viewModel.clearFinished() }) { Text("Clear finished") }
            }
        }
        Spacer(Modifier.height(10.dp))

        if (items.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Nothing here yet.\nPaste a link on the Home tab to download your first video.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(items, key = { it.id }) { item ->
                    DownloadCard(
                        item = item,
                        onCancel = { viewModel.cancelCurrent() },
                        onRemove = { viewModel.removeItem(item.id) },
                        onOpenLibrary = onOpenLibrary,
                    )
                }
                item { Spacer(Modifier.height(4.dp)) }
            }
        }
    }
}

@Composable
private fun DownloadCard(
    item: DownloadItem,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    onOpenLibrary: () -> Unit,
) {
    val platform = detectPlatform(item.url)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                // Thumbnail (or a friendly placeholder tile)
                Box(
                    Modifier
                        .size(width = 92.dp, height = 58.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!item.thumbnail.isNullOrBlank()) {
                        AsyncImage(
                            model = item.thumbnail,
                            contentDescription = item.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(width = 92.dp, height = 58.dp),
                        )
                    } else {
                        Icon(
                            Icons.Filled.VideoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        item.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${platform.label} • ${item.modeLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        formatDate(item.createdAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    when (item.state) {
                        DownloadState.DOWNLOADING -> Text(
                            if (item.progress != null) "Downloading • ${(item.progress * 100).toInt()}%"
                            else "Downloading…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        DownloadState.QUEUED -> Text(
                            "Waiting…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        DownloadState.DONE -> Text(
                            "Downloaded ✓",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        DownloadState.FAILED -> Text(
                            "Failed — tap again from Home, or update the engine in Settings",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                        )
                        DownloadState.CANCELLED -> Text(
                            "Cancelled",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (item.state == DownloadState.DOWNLOADING || item.state == DownloadState.QUEUED) {
                Spacer(Modifier.height(10.dp))
                if (item.progress != null) {
                    LinearProgressIndicator(
                        progress = { item.progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            item.error?.let { err ->
                // Keep only the first line, human-short - full detail stays in logs/files for support.
                Text(
                    err.lineSequence().firstOrNull()?.take(180) ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 3,
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (item.state == DownloadState.DOWNLOADING) {
                    Button(onClick = onCancel) { Text("Cancel") }
                }
                if (item.state == DownloadState.QUEUED) {
                    OutlinedButton(onClick = onRemove) { Text("Remove") }
                }
                if (item.state == DownloadState.DONE) {
                    Button(onClick = onOpenLibrary) { Text("Open in Library") }
                    OutlinedButton(onClick = onRemove) { Text("Dismiss") }
                }
                if (item.state == DownloadState.FAILED || item.state == DownloadState.CANCELLED) {
                    OutlinedButton(onClick = onRemove) { Text("Dismiss") }
                }
            }
        }
    }
}
