package com.kiftd.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kiftd.app.data.Downloader
import com.kiftd.app.data.OfflineFileEntity
import com.kiftd.app.util.Logger

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineScreen(
    downloader: Downloader,
    onBack: () -> Unit,
    onPlay: (OfflineFileEntity) -> Unit
) {
    var records by remember { mutableStateOf<List<OfflineFileEntity>?>(null) }

    suspend fun reload() {
        // PDFs are excluded: their offline form is the reader's page-image
        // cache reached via history, and the raw file cannot be rendered here
        // (opening one used to launch it as a video).
        records = downloader.getCached().filter { fileExt(it.name) != "pdf" }
    }

    LaunchedEffect(Unit) {
        Logger.i("Offline", "loading cached list")
        reload()
    }

    BackHandler { onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Offline cache") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { padding ->
        val body = Modifier.padding(padding)
        val list = records
        if (list == null) {
            Box(body.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        } else if (list.isEmpty()) {
            Box(body.fillMaxSize(), Alignment.Center) {
                Text("No cached videos yet.\nUse the download icon on a video to cache it.")
            }
        } else {
            LazyColumn(body.fillMaxSize()) {
                items(list, key = { it.fileId }) { item ->
                    ListItem(
                        headlineContent = {
                            Text(item.name, maxLines = 1)
                        },
                        supportingContent = {
                            Text(
                                listOfNotNull(
                                    item.folderName.takeIf { it.isNotEmpty() },
                                    formatSize(item.size)
                                ).joinToString(" · "),
                                maxLines = 1
                            )
                        },
                        leadingContent = {
                            Icon(
                                Icons.Default.DownloadForOffline,
                                null,
                                tint = androidx.compose.material3.MaterialTheme.colorScheme.primary
                            )
                        },
                        trailingContent = {
                            IconButton(onClick = {
                                downloader.deleteCache(item.fileId)
                                records = records?.filterNot { it.fileId == item.fileId }
                            }) {
                                Icon(Icons.Default.Delete, "Remove cache")
                            }
                        },
                        modifier = Modifier.clickable {
                            Logger.i("Offline", "play ${item.name} path=${item.path}")
                            onPlay(item)
                        }
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}
