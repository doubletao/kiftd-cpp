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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.unit.dp
import com.kiftd.app.data.Downloader
import com.kiftd.app.data.OfflineFileEntity
import com.kiftd.app.data.PdfCacheEntity
import com.kiftd.app.data.PdfCacheManager
import com.kiftd.app.util.Logger
import kotlinx.coroutines.launch

/** One row: either a cached video (offline_file) or a cached PDF (pdf_cache). */
private sealed interface CacheRow {
    val key: String

    data class Video(val item: OfflineFileEntity) : CacheRow {
        override val key: String get() = "v-${item.fileId}"
    }

    data class Pdf(val item: PdfCacheEntity) : CacheRow {
        override val key: String get() = "p-${item.fileId}"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineScreen(
    downloader: Downloader,
    pdfCache: PdfCacheManager,
    onBack: () -> Unit,
    onPlay: (OfflineFileEntity) -> Unit,
    onOpenPdf: (PdfCacheEntity) -> Unit
) {
    var rows by remember { mutableStateOf<List<CacheRow>?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun reload() {
        // Videos come from the offline_file table; PDFs from pdf_cache (their
        // offline form is the reader's page-image cache, not the raw file).
        val videos = downloader.getCached()
            .filter { fileExt(it.name) != "pdf" }
            .map { CacheRow.Video(it) }
        val pdfs = pdfCache.getCompleted().map { CacheRow.Pdf(it) }
        rows = videos + pdfs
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
        val list = rows
        if (list == null) {
            Box(body.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        } else if (list.isEmpty()) {
            Box(body.fillMaxSize(), Alignment.Center) {
                Text("No cached files yet.\nUse the download icon on a video,\nor Cache on a PDF.")
            }
        } else {
            LazyColumn(body.fillMaxSize()) {
                items(list, key = { it.key }) { row ->
                    when (row) {
                        is CacheRow.Video -> {
                            val item = row.item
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
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                },
                                trailingContent = {
                                    IconButton(onClick = {
                                        downloader.deleteCache(item.fileId)
                                        rows = rows?.filterNot {
                                            it is CacheRow.Video && it.item.fileId == item.fileId
                                        }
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

                        is CacheRow.Pdf -> {
                            val item = row.item
                            ListItem(
                                headlineContent = {
                                    Text(item.name, maxLines = 1)
                                },
                                supportingContent = {
                                    Text(
                                        "${item.totalPages} pages · PDF page cache",
                                        maxLines = 1
                                    )
                                },
                                leadingContent = {
                                    Icon(
                                        Icons.Default.DownloadForOffline,
                                        null,
                                        tint = MaterialTheme.colorScheme.tertiary
                                    )
                                },
                                trailingContent = {
                                    IconButton(onClick = {
                                        val fid = item.fileId
                                        rows = rows?.filterNot {
                                            it is CacheRow.Pdf && it.item.fileId == fid
                                        }
                                        scope.launch { pdfCache.deletePdfCache(fid) }
                                    }) {
                                        Icon(Icons.Default.Delete, "Remove cache")
                                    }
                                },
                                modifier = Modifier.clickable {
                                    Logger.i("Offline", "read pdf ${item.name} file=${item.fileId}")
                                    onOpenPdf(item)
                                }
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}
