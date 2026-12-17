package com.kiftd.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.SessionStore
import com.kiftd.app.data.ShareItem
import com.kiftd.app.util.Logger
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharesScreen(api: ApiClient, session: SessionStore, onBack: () -> Unit) {
    var shares by remember { mutableStateOf<List<ShareItem>?>(null) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current

    suspend fun load() {
        shares = api.myShares()
    }

    LaunchedEffect(Unit) {
        Logger.i("Shares", "loading my shares")
        try {
            load()
        } catch (e: Exception) {
            snackbar.showSnackbar(e.message ?: "load failed")
        }
    }

    BackHandler { onBack() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("My shares") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { padding ->
        val body = Modifier.padding(padding)
        val list = shares
        if (list == null) {
            Box(body.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        } else if (list.isEmpty()) {
            Box(body.fillMaxSize(), Alignment.Center) { Text("No shares yet") }
        } else {
            LazyColumn(body.fillMaxSize()) {
                items(list, key = { it.id }) { share ->
                    ListItem(
                        headlineContent = {
                            Text(share.fileName.ifEmpty { share.fileId.take(8) }, maxLines = 1)
                        },
                        supportingContent = {
                            Text(
                                listOfNotNull(
                                    session.serverUrl.trimEnd('/') + "/s/" + share.id,
                                    share.createdAt.takeIf { it.isNotEmpty() }
                                ).joinToString(" · "),
                                maxLines = 2
                            )
                        },
                        leadingContent = { Icon(Icons.Default.Share, null) },
                        trailingContent = {
                            androidx.compose.foundation.layout.Row {
                                IconButton(onClick = {
                                    val url = session.serverUrl.trimEnd('/') + "/s/" + share.id
                                    clipboard.setText(AnnotatedString(url))
                                    scope.launch { snackbar.showSnackbar("Link copied") }
                                }) {
                                    Icon(Icons.Default.ContentCopy, "Copy link")
                                }
                                IconButton(onClick = {
                                    scope.launch {
                                        try {
                                            Logger.i("Shares", "delete ${share.id}")
                                            api.deleteShare(share.id)
                                            shares = shares?.filterNot { it.id == share.id }
                                            snackbar.showSnackbar("Share deleted")
                                        } catch (e: Exception) {
                                            snackbar.showSnackbar(e.message ?: "delete failed")
                                        }
                                    }
                                }) {
                                    Icon(Icons.Default.Delete, "Delete share")
                                }
                            }
                        }
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}
