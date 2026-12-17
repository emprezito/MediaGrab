package com.mediagrab.app.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.mediagrab.app.Accounts
import com.mediagrab.app.LoginActivity
import com.mediagrab.app.ui.DownloadViewModel
import kotlinx.coroutines.launch

@Composable
fun AccountsScreen(viewModel: DownloadViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }

    // Refresh statuses whenever we return to this screen (e.g. after LoginActivity).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val copied = viewModel.importCookiesBlocking(uri)
                tick++
                Toast.makeText(
                    context,
                    if (copied > 0) "Imported cookies.txt ($copied bytes)" else "File was empty",
                    Toast.LENGTH_LONG,
                ).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    @Suppress("UNUSED_EXPRESSION") tick // read so recomposition re-evaluates statuses

    val genericFile = Accounts.genericCookieFile(context)
    val genericText = if (genericFile.isFile) "Imported cookies.txt saved (${genericFile.length()} bytes)"
        else "No imported cookies.txt"

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Column {
                Text("Accounts", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Sign in once per site. MediaGrab opens the site in a secure in-app window, saves the session on this phone only, and uses it automatically for matching links.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        items(Accounts.sites, key = { it.key }) { site ->
            val signedIn = Accounts.hasSession(context, site.key)
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(site.displayName, style = MaterialTheme.typography.titleSmall)
                        Text(
                            Accounts.statusText(context, site.key),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(onClick = {
                        val intent = Intent(context, LoginActivity::class.java)
                            .putExtra(LoginActivity.EXTRA_SITE_KEY, site.key)
                        context.startActivity(intent)
                    }) { Text("Sign in") }
                    if (signedIn) {
                        OutlinedButton(
                            onClick = {
                                Accounts.signOut(context, site)
                                tick++
                                Toast.makeText(context, "Signed out of ${site.displayName}", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.padding(start = 8.dp),
                        ) { Text("Sign out") }
                    }
                }
            }
        }

        item {
            Text(
                "YouTube is not listed because Google blocks sign-in from app-controlled browsers. For YouTube, use public videos or import an exported cookies.txt below.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Imported cookies.txt", style = MaterialTheme.typography.titleSmall)
                    Text(
                        genericText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            importLauncher.launch(arrayOf("text/plain", "text/*", "*/*"))
                        }) { Text("Import cookies.txt") }
                        if (genericFile.isFile) {
                            OutlinedButton(onClick = {
                                try { genericFile.delete() } catch (e: Exception) { }
                                tick++
                                Toast.makeText(context, "Imported cookies.txt removed", Toast.LENGTH_SHORT).show()
                            }) { Text("Remove") }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
