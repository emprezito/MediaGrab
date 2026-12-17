package com.mediagrab.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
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
        AlertDialog(
            onDismissRequest = {
                viewModel.dismissUpdate(info.versionName)
                dismissedFor = info.versionName
            },
            title = { Text("Update available") },
            text = {
                Text(
                    "MediaGrab ${info.versionName} is ready." +
                        if (info.notes.isNotBlank()) "\n\n${info.notes.take(300)}" else ""
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    dismissedFor = info.versionName // close this session; remind next launch if not installed
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } catch (e: Exception) { }
                }) { Text("Update now") }
            },
            dismissButton = {
                TextButton(onClick = {
                    viewModel.dismissUpdate(info.versionName)
                    dismissedFor = info.versionName
                }) { Text("Later") }
            },
        )
    }
}
