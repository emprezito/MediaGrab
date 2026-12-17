package com.mediagrab.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.mediagrab.app.data.UpdateDownloader
import androidx.compose.ui.platform.LocalContext
import com.mediagrab.app.data.DownloadState
import com.mediagrab.app.ui.screens.AccountsScreen
import com.mediagrab.app.ui.screens.DownloadsScreen
import com.mediagrab.app.ui.screens.HomeScreen
import com.mediagrab.app.ui.screens.LibraryScreen
import com.mediagrab.app.ui.screens.SettingsScreen

private enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Filled.Home),
    DOWNLOADS("Downloads", Icons.Filled.Download),
    LIBRARY("Library", Icons.Filled.VideoLibrary),
    ACCOUNTS("Accounts", Icons.Filled.Person),
    SETTINGS("Settings", Icons.Filled.Settings),
}

@Composable
fun MediaGrabApp(
    viewModel: DownloadViewModel,
    sharedUrl: String?,
    onSharedConsumed: () -> Unit,
) {
    var tabName by rememberSaveable { mutableStateOf(Tab.HOME.name) }
    val tab = Tab.entries.firstOrNull { it.name == tabName } ?: Tab.HOME
    val items by viewModel.items.collectAsState()
    val activeCount = items.count {
        it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED
    }
    val updateInfo by viewModel.updateInfo.collectAsState()
    val updateDownloading by viewModel.updateDownloading.collectAsState()
    val updateDlProgress by viewModel.updateDlProgress.collectAsState()
    val updateDownloadedVersion by viewModel.updateDownloadedVersion.collectAsState()
    var dismissedFor by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tabName = t.name },
                        icon = {
                            if (t == Tab.DOWNLOADS && activeCount > 0) {
                                BadgedBox(badge = { Badge { Text(activeCount.toString()) } }) {
                                    Icon(t.icon, contentDescription = t.label)
                                }
                            } else {
                                Icon(t.icon, contentDescription = t.label)
                            }
                        },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { padding ->
        androidx.compose.foundation.layout.Box(Modifier.padding(padding)) {
            when (tab) {
                Tab.HOME -> HomeScreen(
                    viewModel = viewModel,
                    sharedUrl = sharedUrl,
                    onSharedConsumed = onSharedConsumed,
                    onEnqueued = { tabName = Tab.DOWNLOADS.name },
                )
                Tab.DOWNLOADS -> DownloadsScreen(
                    viewModel = viewModel,
                    onOpenLibrary = { tabName = Tab.LIBRARY.name },
                )
                Tab.LIBRARY -> LibraryScreen()
                Tab.ACCOUNTS -> AccountsScreen(viewModel)
                Tab.SETTINGS -> SettingsScreen(viewModel)
            }
        }
    }

    val info = updateInfo
    if (info != null && dismissedFor != info.versionName) {
        val isDownloaded = updateDownloadedVersion == info.versionName
        AlertDialog(
            onDismissRequest = {
                if (!updateDownloading) {
                    viewModel.dismissUpdate(info.versionName)
                    dismissedFor = info.versionName
                }
            },
            properties = DialogProperties(dismissOnBackPress = !updateDownloading, dismissOnClickOutside = !updateDownloading),
            title = { Text("Update available") },
            text = {
                Column {
                    when {
                        updateDownloading -> {
                            Text("Downloading MediaGrab ${info.versionName} inside the app…")
                            Spacer(Modifier.height(12.dp))
                            val p = updateDlProgress
                            if (p != null) {
                                LinearProgressIndicator(progress = { p })
                                Spacer(Modifier.height(6.dp))
                                Text("${(p * 100).toInt()}%")
                            } else {
                                LinearProgressIndicator()
                            }
                        }
                        isDownloaded -> Text(
                            "Download complete. Tap Install to update — your downloads, sign-ins and settings stay exactly as they are."
                        )
                        else -> Text(
                            "MediaGrab ${info.versionName} is ready." +
                                if (info.notes.isNotBlank()) "\n\n${info.notes.take(300)}" else ""
                        )
                    }
                }
            },
            confirmButton = {
                when {
                    updateDownloading -> TextButton(onClick = { viewModel.cancelUpdateDownload() }) {
                        Text("Cancel download")
                    }
                    isDownloaded -> TextButton(onClick = {
                        try {
                            if (!UpdateDownloader.canInstall(context)) {
                                context.startActivity(UpdateDownloader.installPermissionIntent(context))
                            } else {
                                val apk = viewModel.downloadedApk()
                                if (apk != null) {
                                    context.startActivity(UpdateDownloader.installIntent(context, apk))
                                    dismissedFor = info.versionName
                                }
                            }
                        } catch (e: Exception) { }
                    }) { Text("Install update") }
                    else -> TextButton(onClick = { viewModel.downloadUpdate() }) { Text("Update now") }
                }
            },
            dismissButton = {
                if (!updateDownloading) {
                    TextButton(onClick = {
                        viewModel.dismissUpdate(info.versionName)
                        dismissedFor = info.versionName
                    }) { Text("Later") }
                }
            },
        )
    }
}
