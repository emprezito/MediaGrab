package com.mediagrab.app.ui.screens

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil3.compose.AsyncImage
import com.mediagrab.app.data.DownloadMode
import com.mediagrab.app.ui.DownloadViewModel
import com.mediagrab.app.ui.detectPlatform
import com.mediagrab.app.ui.formatDuration
import com.mediagrab.app.ui.isPlausibleUrl
import com.mediagrab.app.ui.normalizeUrl
import kotlinx.coroutines.delay

/**
 * Consumer-clean Home (v2.1):
 *  - Rounded, softly-shaded link bar with a blue pill Paste button.
 *  - Platform auto-detection: brand icon appears in the field + a chip pops in.
 *  - Preview is fetched automatically ~0.6s after a plausible link appears.
 *  - The Download button only appears after a preview (or as "Download anyway"
 *    if the preview itself fails). No engine status, no logs - that's all
 *    background plumbing and lives in Settings/Downloads behind progress.
 */
@Composable
fun HomeScreen(
    viewModel: DownloadViewModel,
    sharedUrl: String?,
    onSharedConsumed: () -> Unit,
    onEnqueued: () -> Unit,
) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    var url by rememberSaveable { mutableStateOf("") }
    var modeName by rememberSaveable { mutableStateOf(DownloadMode.AUTO.name) }
    var playlist by rememberSaveable { mutableStateOf(false) }
    var selectedFormat by rememberSaveable { mutableIntStateOf(-1) }
    var previewFor by rememberSaveable { mutableStateOf("") }
    var lastAutoFor by rememberSaveable { mutableStateOf("") }
    var refererText by rememberSaveable { mutableStateOf("") }
    var showReferer by rememberSaveable { mutableStateOf(false) }

    val preview by viewModel.preview.collectAsState()
    val previewLoading by viewModel.previewLoading.collectAsState()
    val previewError by viewModel.previewError.collectAsState()
    val previewFormats by viewModel.previewFormats.collectAsState()

    val normalizedUrl = remember(url) { normalizeUrl(url) }
    val platform = remember(normalizedUrl) { detectPlatform(url) }
    val previewReady = preview != null && previewFor == normalizedUrl && previewFor.isNotEmpty()
    val showPlatformChip = isPlausibleUrl(url)

    LaunchedEffect(sharedUrl) {
        val u = sharedUrl?.trim()
        if (!u.isNullOrEmpty()) {
            url = u
            selectedFormat = -1
            previewFor = ""
            lastAutoFor = ""
            onSharedConsumed()
        }
    }

    // Auto-preview: debounced fetch whenever a plausible link settles.
    LaunchedEffect(normalizedUrl) {
        selectedFormat = -1
        if (isPlausibleUrl(url) && normalizedUrl != lastAutoFor && !previewLoading) {
            lastAutoFor = normalizedUrl
            previewFor = normalizedUrl
            delay(650)
            viewModel.preview(normalizedUrl, refererText)
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* downloads proceed either way; permission only controls visibility */ }

    fun maybeRequestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun pasteFromClipboard() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
        if (!text.isNullOrEmpty()) {
            url = text
            previewFor = ""
            lastAutoFor = ""
            selectedFormat = -1
        }
    }

    fun startDownload() {
        val clean = normalizedUrl
        val mode = DownloadMode.entries.firstOrNull { it.name == modeName } ?: DownloadMode.AUTO
        val fmt = previewFormats.getOrNull(selectedFormat)
        maybeRequestNotifications()
        viewModel.enqueue(
            url = clean,
            mode = mode,
            playlist = playlist,
            titleOverride = if (previewReady) preview?.title else null,
            thumbnailOverride = if (previewReady) preview?.thumbnail else null,
            formatLabel = fmt?.first,
            formatSelector = fmt?.second,
            referer = refererText,
        )
        url = ""
        previewFor = ""
        lastAutoFor = ""
        selectedFormat = -1
        onEnqueued()
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Column {
                Text("MediaGrab", style = MaterialTheme.typography.headlineLarge)
                Text(
                    "Download videos & audio from your favorite sites",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item {
            Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .shadow(6.dp, RoundedCornerShape(28.dp), clip = false)
                ) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(28.dp),
                        placeholder = { Text("Paste a video link…") },
                        maxLines = 2,
                        singleLine = false,
                        leadingIcon = {
                            if (platform.iconRes != null) {
                                Icon(
                                    painterResource(platform.iconRes),
                                    contentDescription = platform.label,
                                    tint = if (dark && platform.color == Color(0xFF111111)) MaterialTheme.colorScheme.onSurface else platform.color,
                                    modifier = Modifier.size(22.dp),
                                )
                            } else {
                                Icon(Icons.Filled.Link, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (url.isNotEmpty()) {
                                    IconButton(onClick = {
                                        url = ""
                                        previewFor = ""
                                        lastAutoFor = ""
                                        selectedFormat = -1
                                    }) {
                                        Icon(Icons.Filled.Close, contentDescription = "Clear")
                                    }
                                }
                                Button(
                                    onClick = { pasteFromClipboard() },
                                    shape = RoundedCornerShape(50),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                                    modifier = Modifier.padding(end = 6.dp),
                                ) { Text("Paste") }
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surface,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                            disabledBorderColor = Color.Transparent,
                            cursorColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }

                TextButton(onClick = { showReferer = !showReferer }, contentPadding = PaddingValues(0.dp)) {
                    Text(
                        if (showReferer) "Hide referer" else "Protected link? Add referer",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                AnimatedVisibility(visible = showReferer) {
                    OutlinedTextField(
                        value = refererText,
                        onValueChange = { refererText = it },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        placeholder = { Text("Referer URL, e.g. https://site.com/") },
                        singleLine = true,
                    )
                }

                AnimatedVisibility(
                    visible = showPlatformChip,
                    enter = fadeIn() + scaleIn() + expandVertically(),
                ) {
                    Row(
                        Modifier
                            .padding(top = 10.dp)
                            .background(platform.color.copy(alpha = 0.12f), RoundedCornerShape(50))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        platform.iconRes?.let { res ->
                            Icon(
                                painterResource(res),
                                contentDescription = platform.label,
                                tint = if (dark && platform.color == Color(0xFF111111)) MaterialTheme.colorScheme.onSurface else platform.color,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            platform.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                if (previewLoading) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("  Getting video details…", style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        if (!previewReady && !previewLoading) {
            item {
                if (previewError != null && previewFor == normalizedUrl) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Column(Modifier.padding(14.dp)) {
                            Text("Couldn't load the preview", style = MaterialTheme.typography.titleSmall)
                            Text(
                                previewError!!.lineSequence().firstOrNull()?.take(160) ?: "Something went wrong",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    viewModel.clearPreviewError()
                                    previewFor = normalizedUrl
                                    viewModel.preview(normalizedUrl, refererText)
                                }) { Text("Try again") }
                                Button(onClick = { startDownload() }) { Text("Download anyway") }
                            }
                        }
                    }
                } else if (url.isBlank()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            Icons.Filled.Link,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(36.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Paste a link above — the video preview will appear here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item {
            // Download-as / Quality are always visible: a pasted link may be an image
            // post with no video formats, and hiding the dropdowns made Quality unreachable.
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BrandedDropdown(
                    caption = "Download as",
                    value = DownloadMode.entries.firstOrNull { it.name == modeName }?.label ?: "Auto",
                    options = DownloadMode.entries.map { it.label },
                    selectedIndex = DownloadMode.entries.indexOfFirst { it.name == modeName },
                    onSelect = { modeName = DownloadMode.entries[it].name },
                    modifier = Modifier.weight(1f),
                )
                BrandedDropdown(
                    caption = "Quality",
                    value = previewFormats.getOrNull(selectedFormat)?.first ?: "Best quality",
                    options = listOf("Best quality") + previewFormats.map { it.first },
                    selectedIndex = selectedFormat + 1,
                    onSelect = { selectedFormat = it - 1 },
                    enabled = previewFormats.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                )
            }
        }

        item {
        AnimatedVisibility(visible = previewReady, enter = fadeIn() + expandVertically()) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                preview?.let { p ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column {
                            (p.thumbnail ?: normalizedUrl.takeIf { looksLikeMediaFile(it) })?.let { thumb ->
                                AsyncImage(
                                    model = thumb,
                                    contentDescription = p.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxWidth().height(190.dp),
                                )
                            }
                            Column(Modifier.padding(14.dp)) {
                                Text(p.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val meta = listOfNotNull(
                                    p.uploader,
                                    formatDuration(p.durationSec).takeIf { p.durationSec > 0 },
                                ).joinToString(" • ")
                                if (meta.isNotEmpty()) {
                                    Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Whole playlist", modifier = Modifier.weight(1f))
                    Switch(checked = playlist, onCheckedChange = { playlist = it })
                }

                Button(
                    onClick = { startDownload() },
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(28.dp),
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null)
                    Spacer(Modifier.height(1.dp))
                    Text(
                        previewFormats.getOrNull(selectedFormat)?.let { "Download • ${it.first}" } ?: "Download",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
        }

        item { Spacer(Modifier.height(20.dp)) }
    }
}

/** True when the URL points straight at a media file (image/video/audio). */
private fun looksLikeMediaFile(url: String): Boolean {
    val path = url.substringBefore('?').substringBefore('#').lowercase()
    val ext = path.substringAfterLast('.', "")
    return ext in setOf(
        "mp4", "mkv", "webm", "mov", "m4v", "mp3", "m4a", "wav", "opus", "aac", "ogg", "flac",
        "jpg", "jpeg", "png", "gif", "webp", "avif",
    )
}

/** Branded pill button that opens a dropdown listing all options (with a check on the current one). */
@Composable
private fun BrandedDropdown(
    caption: String,
    value: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        Button(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(50),
            contentPadding = PaddingValues(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                Text(
                    caption,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.72f),
                )
                Text(
                    value,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEachIndexed { idx, option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    trailingIcon = {
                        if (idx == selectedIndex) Icon(Icons.Filled.Check, contentDescription = null)
                    },
                    onClick = {
                        expanded = false
                        onSelect(idx)
                    },
                )
            }
        }
    }
}
