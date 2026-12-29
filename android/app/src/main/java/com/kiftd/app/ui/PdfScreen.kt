package com.kiftd.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.DownloadService
import com.kiftd.app.data.FileItem
import com.kiftd.app.data.PdfCacheManager
import com.kiftd.app.data.PdfPagesMeta
import com.kiftd.app.data.ReadProgressStore
import com.kiftd.app.data.toMeta
import com.kiftd.app.util.Logger
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Vertical-scroll PDF reader loading server-rendered page images (same as the
 * web ReadView): chapter bar, restored/debounced progress into [readStore],
 * and per-page image caching via [cache].
 */
@Composable
fun PdfScreen(
    file: FileItem,
    folderId: String,
    folderName: String,
    chapters: List<FileItem>,
    api: ApiClient,
    readStore: ReadProgressStore,
    cache: PdfCacheManager,
    onClose: () -> Unit
) {
    var currentFile by remember(file.id) { mutableStateOf(file) }
    var meta by remember { mutableStateOf<PdfPagesMeta?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var currentPage by remember { mutableStateOf(1) }
    var pendingRestore by remember { mutableStateOf(1) }
    var localPages by remember { mutableStateOf<Set<Int>?>(null) }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    // Page images need the session cookie: build a loader on the shared
    // ApiClient OkHttp client (carries the cookie jar).
    val imageLoader = remember(context) {
        ImageLoader.Builder(context.applicationContext)
            .callFactory(api.http)
            .build()
    }
    val progress by cache.progress.collectAsState()
    val doneIds by cache.doneIds.collectAsState()
    val fileProgress = progress[currentFile.id]
    val isDone = currentFile.id in doneIds

    // Detached from rememberCoroutineScope so the final save still lands after
    // this composable leaves composition (see DisposableEffect below).
    fun saveProgressNow() {
        val total = meta?.pages ?: return
        if (total <= 0) return
        val page = currentPage
        val id = currentFile.id
        val name = currentFile.name
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { readStore.save(folderId, id, page, total, name, folderName) }
                .onFailure { Logger.e("Pdf", "save failed: ${it.message}") }
        }
    }

    fun switchChapter(dir: Int) {
        val idx = chapters.indexOfFirst { it.id == currentFile.id }
        val target = chapters.getOrNull(idx + dir) ?: return
        saveProgressNow()
        currentFile = target
    }

    // Page files already on disk; refreshed whenever this file's cache job ticks.
    LaunchedEffect(currentFile.id, fileProgress) {
        localPages = withContext(Dispatchers.IO) { cache.existingPages(currentFile.id) }
    }

    // Meta: server first (persisted for offline), local row as offline fallback.
    LaunchedEffect(currentFile.id) {
        meta = null
        loadError = null
        val rec = readStore.get(folderId)
        pendingRestore =
            if (rec != null && rec.fileId == currentFile.id && rec.page >= 1) rec.page else 1
        try {
            val m = api.pdfPages(currentFile.id)
            cache.saveMeta(currentFile.id, folderId, currentFile.name, m)
            meta = m
        } catch (e: Exception) {
            val row = cache.getCachedMeta(currentFile.id)
            if (row != null && row.totalPages > 0) {
                Logger.i("Pdf", "offline meta file=${currentFile.id} pages=${row.totalPages}")
                meta = row.toMeta()
            } else {
                loadError = e.message ?: "Failed to load PDF"
            }
        }
    }

    // Jump to the restored page once items exist.
    LaunchedEffect(meta, pendingRestore) {
        val m = meta ?: return@LaunchedEffect
        if (m.pages <= 0) return@LaunchedEffect
        listState.scrollToItem(pendingRestore.coerceIn(1, m.pages) - 1)
    }

    // Track the page under the top of the viewport.
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .collect { currentPage = it + 1 }
    }

    // Debounced save while reading (web: 1.5s after the last scroll).
    LaunchedEffect(currentPage, currentFile.id, meta?.pages) {
        if (meta?.pages?.let { it > 0 } != true) return@LaunchedEffect
        delay(1_500)
        saveProgressNow()
    }

    DisposableEffect(Unit) {
        onDispose { saveProgressNow() }
    }

    BackHandler { saveProgressNow(); onClose() }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.85f))
                .padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            IconButton(onClick = { saveProgressNow(); onClose() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
            }
            Text(
                currentFile.name,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            val chIdx = chapters.indexOfFirst { it.id == currentFile.id }
            if (chapters.size > 1 && chIdx >= 0) {
                val hasPrev = chIdx > 0
                val hasNext = chIdx < chapters.lastIndex
                IconButton(onClick = { switchChapter(-1) }, enabled = hasPrev) {
                    Icon(
                        Icons.Default.ChevronLeft,
                        "Previous chapter",
                        tint = if (hasPrev) Color.White else Color.White.copy(alpha = 0.3f)
                    )
                }
                Text(
                    "章 ${chIdx + 1}/${chapters.size}",
                    color = Color.White,
                    maxLines = 1,
                    style = MaterialTheme.typography.labelMedium
                )
                IconButton(onClick = { switchChapter(1) }, enabled = hasNext) {
                    Icon(
                        Icons.Default.ChevronRight,
                        "Next chapter",
                        tint = if (hasNext) Color.White else Color.White.copy(alpha = 0.3f)
                    )
                }
            }
            when {
                fileProgress != null -> Text(
                    if (fileProgress.total > 0) "${fileProgress.cached}/${fileProgress.total}"
                    else "…",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )

                isDone -> Icon(
                    Icons.Default.CheckCircle,
                    "Cached",
                    tint = Color(0xFF4CAF50),
                    modifier = Modifier.size(20.dp).padding(end = 4.dp)
                )

                meta != null -> IconButton(
                    onClick = {
                        cache.cacheAll(currentFile.id, folderId, currentFile.name)
                        // Keep the process alive for multi-minute page jobs.
                        DownloadService.start(context)
                    }
                ) {
                    Icon(Icons.Default.DownloadForOffline, "Cache", tint = Color.White)
                }
            }
        }

        when {
            loadError != null -> Box(
                Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Cannot open PDF", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        loadError ?: "",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 32.dp)
                    )
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick = { saveProgressNow(); onClose() }) { Text("Close") }
                }
            }

            meta == null -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White)
            }

            else -> {
                val m = meta!!
                val lp = localPages
                LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
                    items(m.pages) { idx ->
                        val page = idx + 1
                        val h = m.heights.getOrNull(page - 1)?.takeIf { it > 0 }
                            ?: m.height.takeIf { it > 0 }
                        val ratio =
                            if (h != null && m.width > 0) m.width.toFloat() / h else null
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .then(
                                    if (ratio != null) Modifier.aspectRatio(ratio)
                                    else Modifier.height(560.dp)
                                )
                                .padding(vertical = 1.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            // Page number behind the image: loading fallback and
                            // error state need no listeners.
                            Text(
                                "$page",
                                color = Color(0xFF444444),
                                style = MaterialTheme.typography.headlineMedium
                            )
                            val model: Any =
                                if (lp != null && page in lp) File(cache.dirFor(currentFile.id), "$page.jpg")
                                else api.pdfPageUrl(currentFile.id, page)
                            AsyncImage(
                                model = model,
                                contentDescription = "Page $page",
                                contentScale = ContentScale.Fit,
                                imageLoader = imageLoader,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }
}
