package com.mediagrab.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.mediagrab.app.data.MediaGrabPrefs
import com.mediagrab.app.ui.DownloadViewModel

@Composable
fun SettingsScreen(viewModel: DownloadViewModel) {
    val context = LocalContext.current
    val engineVersion by viewModel.engineVersion.collectAsState()
    val engineStatus by viewModel.engineStatus.collectAsState()
    val updating by viewModel.updating.collectAsState()
    val updateChecking by viewModel.updateChecking.collectAsState()
    val updateStatus by viewModel.updateStatus.collectAsState()
    val appVersion = remember {
        try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?" }
        catch (e: Exception) { "?" }
    }

    var autoSave by remember { mutableStateOf(MediaGrabPrefs.autoSaveLogin(context)) }
    var notifGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        )
    }
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> notifGranted = granted }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("Download engine (yt-dlp)", style = MaterialTheme.typography.titleSmall)
                Text("Engine version: $engineVersion", style = MaterialTheme.typography.bodyMedium)
                Text(
                    engineStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { viewModel.updateEngine() },
                        enabled = !updating,
                    ) { Text(if (updating) "Updating…" else "Update yt-dlp engine") }
                    if (updating) {
                        CircularProgressIndicator(Modifier.padding(start = 12.dp))
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Sites change constantly — if downloads suddenly fail, update the engine first (see guide Ch.10.2).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("App updates", style = MaterialTheme.typography.titleSmall)
                Text("Current version: $appVersion", style = MaterialTheme.typography.bodyMedium)
                updateStatus?.let { msg ->
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { viewModel.checkForUpdate(manual = true) },
                    enabled = !updateChecking,
                ) { Text(if (updateChecking) "Checking…" else "Check for updates") }
                Spacer(Modifier.height(4.dp))
                Text(
                    "MediaGrab also checks automatically when it opens and pops up when a new version is ready.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Auto-save login session", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "When an in-app sign-in is detected, save the session automatically a few seconds later. You can still save manually from the login screen.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = autoSave,
                        onCheckedChange = {
                            autoSave = it
                            MediaGrabPrefs.setAutoSaveLogin(context, it)
                        },
                    )
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("Download notifications", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (notifGranted) "Allowed — progress shows while downloading."
                    else "Not allowed — downloads still run; progress just isn't shown outside the app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!notifGranted && Build.VERSION.SDK_INT >= 33) {
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                        Text("Allow notifications")
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("Save location", style = MaterialTheme.typography.titleSmall)
                Text(viewModel.downloadDirPath(), style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Files organise themselves by site (…/MediaGrab/YouTube/…, …/TikTok/…). A folder picker is planned for a future version.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("About", style = MaterialTheme.typography.titleSmall)
                Text(
                    "MediaGrab 2.0 • Jetpack Compose UI\nEngine: youtubedl-android 0.18.1 (yt-dlp + ffmpeg + QuickJS)\n\nOpen-source components: yt-dlp, gallery-dl (desktop), ffmpeg, Coil, AndroidX. See the Complete Guide PDF (Ch.13.4) for licensing notes. Download only content you own or have permission to download.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
