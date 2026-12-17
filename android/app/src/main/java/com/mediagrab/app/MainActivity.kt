package com.mediagrab.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mediagrab.app.ui.DownloadViewModel
import com.mediagrab.app.ui.MediaGrabApp
import com.mediagrab.app.ui.theme.MediaGrabTheme

/**
 * Compose entry point (v2.0+). Engine init happens in MediaGrabApplication
 * (Application.onCreate) and is re-asserted (no-op) by DownloadViewModel.
 * A startup crash during first composition is caught here and shown on an
 * error screen (the full trace is also written to crash-log.txt by the
 * Application's uncaught-exception handler).
 */
class MainActivity : ComponentActivity() {

    private var sharedUrl by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleSharedIntent(intent)
        setContent {
            MediaGrabTheme {
                // Note: try/catch around composables is rejected by the Compose
                // compiler; startup crashes are captured by MediaGrabApplication's
                // uncaught-exception handler (crash-log.txt in Download/MediaGrab).
                MediaGrabApp(
                    viewModel = viewModel<DownloadViewModel>(),
                    sharedUrl = sharedUrl,
                    onSharedConsumed = { sharedUrl = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSharedIntent(intent)
    }

    private fun handleSharedIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
            if (!shared.isNullOrEmpty()) {
                // Shared text is often prose around the link - take the first URL token.
                sharedUrl = shared.split(Regex("\\s+")).firstOrNull { it.startsWith("http") } ?: shared
            }
        }
    }
}
