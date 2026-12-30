package com.kiftd.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.app.Activity
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Task
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kiftd.app.KiftdApp
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.DownloadService
import com.kiftd.app.data.FileItem
import com.kiftd.app.data.FolderBrief
import com.kiftd.app.data.FolderItem
import com.kiftd.app.data.OfflineFileEntity
import com.kiftd.app.data.Pagination
import com.kiftd.app.data.PlayProgressEntity
import com.kiftd.app.data.TranscodePreset
import com.kiftd.app.util.Logger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class BrowseUiState(
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val stack: List<FolderBrief> = listOf(FolderBrief("root", "ROOT")),
    val folders: List<FolderItem> = emptyList(),
    val files: List<FileItem> = emptyList(),
    val pagination: Pagination? = null,
    val skipIntro: Double = 0.0,
    val skipOutro: Double = 0.0
) {
    val current: FolderBrief get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1
}

internal class BrowseViewModel(private val api: ApiClient) : ViewModel() {
    var state by mutableStateOf(BrowseUiState())
        private set

    var pendingPlayFileId by mutableStateOf<String?>(null)

    init {
        load(1)
    }

    fun load(page: Int = 1) {
        val folderId = state.stack.last().id
        Logger.i("Browse", "load folder=$folderId page=$page")
        viewModelScope.launch {
            if (page == 1) state = state.copy(loading = true, error = null)
            else state = state.copy(loadingMore = true, error = null)
            try {
                val resp = api.folders(folderId, page)
                Logger.i(
                    "Browse",
                    "folder=$folderId page=$page -> ${resp.folders.size} folders " +
                        "${resp.files.size} files / ${resp.pagination.totalFiles} total"
                )
                state = if (page == 1) {
                    state.copy(
                        loading = false,
                        folders = resp.folders,
                        files = resp.files,
                        pagination = resp.pagination,
                        skipIntro = resp.skipIntro,
                        skipOutro = resp.skipOutro
                    )
                } else {
                    state.copy(
                        loadingMore = false,
                        files = state.files + resp.files,
                        pagination = resp.pagination
                    )
                }
            } catch (e: Exception) {
                Logger.e("Browse", "load folder=$folderId page=$page failed", e)
                state = state.copy(loading = false, loadingMore = false, error = e.message ?: "load failed")
            }
        }
    }

    fun openFolder(folder: FolderItem) {
        Logger.i("Browse", "open folder=${folder.id} name=${folder.name}")
        state = state.copy(stack = state.stack + FolderBrief(folder.id, folder.name))
        load(1)
    }

    fun loadMore() {
        val p = state.pagination ?: return
        if (state.loading || state.loadingMore || state.files.size >= p.totalFiles) return
        load(p.page + 1)
    }

    fun goBack(): Boolean {
        if (state.stack.size <= 1) return false
        state = state.copy(stack = state.stack.dropLast(1))
        Logger.i("Browse", "back -> folder=${state.stack.last().id}")
        load(1)
        return true
    }

    /** Rebuild the folder stack from the server breadcrumb and open the history file.
     *  Needs the network; offline playback should go through the local cache instead. */
    fun openHistory(item: PlayProgressEntity, onError: (String) -> Unit = {}) {
        viewModelScope.launch {
            try {
                Logger.i("Browse", "history jump folder=${item.folderId} file=${item.fileId}")
                val resp = api.folders(item.folderId)
                val stack = buildList {
                    add(FolderBrief("root", "ROOT"))
                    for (b in resp.breadcrumb) {
                        if (b.id.isNotEmpty() && b.id != "root" && b.id != item.folderId) add(b)
                    }
                    add(FolderBrief(item.folderId, item.folderName.ifEmpty { item.folderId }))
                }
                pendingPlayFileId = item.fileId
                state = state.copy(
                    stack = stack,
                    folders = emptyList(),
                    files = emptyList(),
                    pagination = null,
                    error = null
                )
                load(1)
            } catch (e: Exception) {
                Logger.e("Browse", "history jump failed", e)
                onError(e.message ?: "jump failed")
            }
        }
    }

    fun refresh() = load(1)

    fun setSkip(intro: Double, outro: Double) {
        state = state.copy(skipIntro = intro, skipOutro = outro)
    }
}

private val VIDEO_EXTS = setOf(
    "mp4", "mkv", "avi", "mov", "webm", "flv", "ts", "m4v",
    "rmvb", "wmv", "mpg", "mpeg", "3gp", "rm", "f4v"
)

internal fun fileExt(name: String): String = name.substringAfterLast('.', "").lowercase()

/** Episode list + folder skip settings for playback opened outside the folder view. */
private data class FolderPlay(
    val episodes: List<Episode>,
    val skipIntro: Double,
    val skipOutro: Double
)

/** KIFTD_NATURAL-ish ordering: digit runs compare as numbers, rest lexicographically. */
private fun naturalCompare(a: String, b: String): Int {
    val x = a.lowercase()
    val y = b.lowercase()
    var i = 0
    var j = 0
    while (i < x.length && j < y.length) {
        val cx = x[i]
        val cy = y[j]
        if (cx.isDigit() && cy.isDigit()) {
            var i2 = i
            while (i2 < x.length && x[i2].isDigit()) i2++
            var j2 = j
            while (j2 < y.length && y[j2].isDigit()) j2++
            val nx = x.substring(i, i2).trimStart('0')
            val ny = y.substring(j, j2).trimStart('0')
            if (nx.length != ny.length) return nx.length - ny.length
            val cmp = nx.compareTo(ny)
            if (cmp != 0) return cmp
            i = i2
            j = j2
        } else {
            if (cx != cy) return cx.compareTo(cy)
            i++
            j++
        }
    }
    return (x.length - i) - (y.length - j)
}

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> "%.1f KB".format(bytes / (1L shl 10).toDouble())
    else -> "$bytes B"
}

private val CACHED_GREEN = Color(0xFF2E7D32)

private data class DeleteRequest(val isFolder: Boolean, val id: String, val name: String)

private data class MoveTarget(val isFolder: Boolean, val id: String, val name: String, val parentId: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(api: ApiClient, onLogout: () -> Unit) {
    val vm: BrowseViewModel = viewModel(factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = BrowseViewModel(api) as T
    })
    val state = vm.state
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val app = remember(context) { context.applicationContext as KiftdApp }
    var playingFile by remember { mutableStateOf<FileItem?>(null) }
    var playingLocal by remember { mutableStateOf<String?>(null) }
    // Playback context is captured at open time so progress is saved to the
    // record's own folder even when jumping straight from history (no navigation).
    var playingFolderId by remember { mutableStateOf("") }
    var playingFolderName by remember { mutableStateOf("") }
    var playingSkipIntro by remember { mutableStateOf(0.0) }
    var playingSkipOutro by remember { mutableStateOf(0.0) }
    // Video episodes of the opened folder, in server (natural-sorted) order; null
    // for single-episode playback (offline/history-local records).
    var playingPlaylist by remember { mutableStateOf<List<Episode>?>(null) }
    // PDF reader context: file + folder captured at open time, chapters = all
    // PDFs of the opened folder in listing order (web chapter semantics).
    var readingFile by remember { mutableStateOf<FileItem?>(null) }
    var readingFolderId by remember { mutableStateOf("") }
    var readingFolderName by remember { mutableStateOf("") }
    var readingChapters by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var showHistory by remember { mutableStateOf(false) }
    var showOffline by remember { mutableStateOf(false) }
    var showTasks by remember { mutableStateOf(false) }
    var showShares by remember { mutableStateOf(false) }
    var showSkipDialog by remember { mutableStateOf(false) }
    var selectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var topMenu by remember { mutableStateOf(false) }
    var expandedMenuId by remember { mutableStateOf<String?>(null) }
    var deleteRequest by remember { mutableStateOf<DeleteRequest?>(null) }
    var moveRequest by remember { mutableStateOf<MoveTarget?>(null) }
    var clearTranscodeRequest by remember { mutableStateOf<FileItem?>(null) }
    var transcodeFile by remember { mutableStateOf<FileItem?>(null) }
    var transcodePresets by remember { mutableStateOf<Map<String, TranscodePreset>?>(null) }
    var transcodeStatuses by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    // Timestamp of the last back press at the folder root (double-press exits).
    var lastBackPressed by remember { mutableStateOf(0L) }

    val progressMap by app.downloader.progress.collectAsState()
    val cachedIds by app.downloader.cachedIds.collectAsState()
    val videoFailedIds by app.downloader.failedIds.collectAsState()
    val pdfDoneIds by app.pdfCache.doneIds.collectAsState()
    val pdfFailedIds by app.pdfCache.failedIds.collectAsState()
    val pdfProgressMap by app.pdfCache.progress.collectAsState()

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> Logger.i("Browse", "POST_NOTIFICATIONS granted=$granted") }

    // Episode playlist for the current folder: video files in listing order with
    // their cached local paths (cached episodes play from disk).
    suspend fun buildPlaylist(): List<Episode> {
        val cached = app.downloader.getCached().associateBy { it.fileId }
        return state.files
            .filter { fileExt(it.name) in VIDEO_EXTS }
            .map { Episode(it, cached[it.id]?.path) }
    }

    // Playlist + skip settings for playback opened outside the folder view
    // (history/offline entries). Server listing first — all pages, natural
    // order, includes uncached episodes — falling back to this folder's cached
    // videos when the server is unreachable. Null when nothing is playable.
    suspend fun loadFolderPlay(folderId: String): FolderPlay? {
        val cached = app.downloader.getCached()
        val cachedById = cached.associateBy { it.fileId }
        var skipIntro = 0.0
        var skipOutro = 0.0
        val serverFiles = runCatching {
            var page = 1
            val all = mutableListOf<FileItem>()
            while (true) {
                val resp = api.folders(folderId, page)
                if (page == 1) {
                    skipIntro = resp.skipIntro
                    skipOutro = resp.skipOutro
                }
                all += resp.files
                if (resp.files.isEmpty() || all.size >= resp.pagination.totalFiles) break
                page++
            }
            all
        }.getOrNull()
        if (serverFiles != null) {
            val eps = serverFiles.filter { fileExt(it.name) in VIDEO_EXTS }
                .map { Episode(it, cachedById[it.id]?.path) }
            if (eps.isNotEmpty()) return FolderPlay(eps, skipIntro, skipOutro)
        }
        val eps = cached
            .filter { it.folderId == folderId && fileExt(it.name) in VIDEO_EXTS }
            .sortedWith { a, b -> naturalCompare(a.name, b.name) }
            .map { Episode(FileItem(it.fileId, it.name, it.size), it.path) }
        return if (eps.isNotEmpty()) FolderPlay(eps, skipIntro, skipOutro) else null
    }

    // Chapter list for a PDF opened outside the folder view (history entry):
    // this folder's PDFs in server order, or just the file itself when the
    // server is unreachable.
    suspend fun loadFolderPdfs(folderId: String, fallback: FileItem): List<FileItem> {
        val pdfs = runCatching {
            var page = 1
            val all = mutableListOf<FileItem>()
            while (true) {
                val resp = api.folders(folderId, page)
                all += resp.files
                if (resp.files.isEmpty() || all.size >= resp.pagination.totalFiles) break
                page++
            }
            all.filter { fileExt(it.name) == "pdf" }
        }.getOrNull() ?: return listOf(fallback)
        return if (pdfs.any { it.id == fallback.id }) pdfs else listOf(fallback)
    }

    // Push local progress records to the server (no-op when offline: the dirty
    // flags survive and the next attempt retries). delayMs lets the caller wait
    // for a just-issued local save to land in Room first.
    fun pushProgress(delayMs: Long = 0) {
        scope.launch {
            if (delayMs > 0) delay(delayMs)
            runCatching { app.progressStore.syncWithServer(api) }
                .onFailure { Logger.i("Sync", "push failed: ${it.message}") }
            runCatching { app.readStore.syncWithServer(api) }
                .onFailure { Logger.i("Sync", "read push failed: ${it.message}") }
        }
    }

    fun downloadFiles(files: List<FileItem>, target: Int) {
        if (files.isEmpty()) return
        val folderId = state.current.id
        val folderName = state.current.name
        Logger.i("Browse", "download queued n=${files.size} target=$target folder=$folderName")
        scope.launch {
            app.downloader.enqueue(files, folderId, folderName, target)
            DownloadService.start(context)
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            selectMode = false
            selectedIds = emptySet()
            snackbar.showSnackbar("Queued ${files.size} file(s)")
        }
    }

    /** Start PDF page-image caching with foreground-service keep-alive. */
    fun cachePdfs(files: List<FileItem>) {
        if (files.isEmpty()) return
        val folderId = state.current.id
        files.forEach { app.pdfCache.cacheAll(it.id, folderId, it.name) }
        // Long multi-page jobs die with the process otherwise; the service watches
        // pdfCache.progress and keeps the app alive while caching.
        DownloadService.start(context)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun shareFile(file: FileItem) {
        scope.launch {
            try {
                val id = api.createShare(file.id)
                val url = app.session.serverUrl.trimEnd('/') + "/s/" + id
                clipboard.setText(AnnotatedString(url))
                Logger.i("Browse", "share created file=${file.id} id=$id")
                snackbar.showSnackbar("Share link copied")
            } catch (e: Exception) {
                Logger.e("Browse", "share failed", e)
                snackbar.showSnackbar(e.message ?: "Share failed")
            }
        }
    }

    fun startTranscode(file: FileItem) {
        scope.launch {
            val status = runCatching { api.transcodeStatus(file.id) }.getOrDefault("none")
            when (status) {
                "pending", "transcoding" -> snackbar.showSnackbar("Transcode already running")
                "done" -> clearTranscodeRequest = file
                else -> {
                    transcodeFile = file
                    transcodePresets = null
                    try {
                        val cfg = api.transcodeConfig()
                        if (!cfg.enabled || cfg.presets.isEmpty()) {
                            transcodeFile = null
                            snackbar.showSnackbar("Transcode is disabled on server")
                        } else {
                            transcodePresets = cfg.presets
                        }
                    } catch (e: Exception) {
                        transcodeFile = null
                        snackbar.showSnackbar(e.message ?: "Transcode config failed")
                    }
                }
            }
        }
    }

    // Batch-fetch transcode status for video files when the listing changes.
    suspend fun fetchTranscodeStatuses(ids: List<String>): Map<String, String> = coroutineScope {
        ids.chunked(8).flatMap { batch ->
            batch.map { id ->
                async { id to runCatching { api.transcodeStatus(id) }.getOrNull() }
            }.awaitAll()
        }.mapNotNull { (id, s) -> s?.let { id to it } }.toMap()
    }

    LaunchedEffect(state.files) {
        val videoIds = state.files
            .filter { fileExt(it.name) in VIDEO_EXTS }
            .map { it.id }
        if (videoIds.isEmpty()) {
            transcodeStatuses = emptyMap()
            return@LaunchedEffect
        }
        transcodeStatuses = fetchTranscodeStatuses(videoIds).filterValues { it != "none" }
    }

    // Poll active tasks (also picks up newly submitted ones via state change).
    val hasActiveTranscode =
        transcodeStatuses.values.any { it == "pending" || it == "transcoding" }
    LaunchedEffect(hasActiveTranscode) {
        if (!hasActiveTranscode) return@LaunchedEffect
        while (true) {
            delay(3_000)
            val active = transcodeStatuses
                .filterValues { it == "pending" || it == "transcoding" }
                .keys
                .toSet()
            if (active.isEmpty()) break
            val updated = fetchTranscodeStatuses(active.toList())
            transcodeStatuses = transcodeStatuses.filterKeys { it !in active } +
                updated.filterValues { it != "none" }
        }
    }

    LaunchedEffect(state.files, vm.pendingPlayFileId) {
        val id = vm.pendingPlayFileId ?: return@LaunchedEffect
        state.files.find { it.id == id }?.let {
            playingFolderId = state.current.id
            playingFolderName = state.current.name
            playingSkipIntro = state.skipIntro
            playingSkipOutro = state.skipOutro
            playingPlaylist = buildPlaylist()
            playingFile = it
            vm.pendingPlayFileId = null
        }
    }

    // Keep the server current while a video plays or a PDF is read: local saves
    // run every 15s, push them every 30s so other devices see progress without
    // waiting for the next app launch.
    val activelyUsing = playingFile != null || readingFile != null
    LaunchedEffect(activelyUsing) {
        if (!activelyUsing) return@LaunchedEffect
        while (true) {
            delay(30_000)
            pushProgress()
        }
    }

    BackHandler(
        enabled = playingFile == null && readingFile == null &&
            !showHistory && !showOffline && !showTasks && !showShares
    ) {
        when {
            selectMode -> {
                selectMode = false
                selectedIds = emptySet()
            }

            expandedMenuId != null -> expandedMenuId = null
            deleteRequest != null -> deleteRequest = null
            moveRequest != null -> moveRequest = null
            clearTranscodeRequest != null -> clearTranscodeRequest = null
            transcodeFile != null -> transcodeFile = null
            state.canGoBack -> vm.goBack()
            else -> {
                // At the folder root: double-press back exits the app.
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackPressed < 2_000) {
                    (context as? Activity)?.finish()
                } else {
                    lastBackPressed = now
                    scope.launch { snackbar.showSnackbar("Press back again to exit") }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (selectMode) "${selectedIds.size} selected" else state.current.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    when {
                        selectMode -> IconButton(onClick = {
                            selectMode = false
                            selectedIds = emptySet()
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Exit select")
                        }

                        state.canGoBack -> IconButton(onClick = { vm.goBack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                actions = {
                    if (selectMode) {
                        IconButton(onClick = {
                            val all = state.files.map { it.id }.toSet()
                            selectedIds = if (selectedIds == all) emptySet() else all
                        }) {
                            Icon(Icons.Default.PlaylistAddCheck, contentDescription = "Select all")
                        }
                    } else {
                        IconButton(onClick = { showOffline = true }) {
                            Icon(Icons.Default.Storage, contentDescription = "Offline cache")
                        }
                        IconButton(onClick = { showHistory = true }) {
                            Icon(Icons.Default.History, contentDescription = "History")
                        }
                        IconButton(onClick = { topMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "More")
                        }
                        DropdownMenu(expanded = topMenu, onDismissRequest = { topMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Cache file") },
                                leadingIcon = {
                                    Icon(Icons.Default.PlaylistAddCheck, null)
                                },
                                onClick = {
                                    topMenu = false
                                    selectMode = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Save log") },
                                leadingIcon = { Icon(Icons.Default.FileDownload, null) },
                                onClick = {
                                    topMenu = false
                                    val result = Logger.exportToDownloads(context)
                                    scope.launch {
                                        snackbar.showSnackbar(
                                            result.fold(
                                                { "Log saved to Download/$it" },
                                                { "Log export failed: ${it.message}" }
                                            )
                                        )
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Jump in/out") },
                                leadingIcon = { Icon(Icons.Default.SkipNext, null) },
                                onClick = {
                                    topMenu = false
                                    showSkipDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Tasks") },
                                leadingIcon = { Icon(Icons.Default.Task, null) },
                                onClick = {
                                    topMenu = false
                                    showTasks = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("My shares") },
                                leadingIcon = { Icon(Icons.Default.Share, null) },
                                onClick = {
                                    topMenu = false
                                    showShares = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Logout") },
                                leadingIcon = {
                                    Icon(Icons.AutoMirrored.Filled.Logout, null)
                                },
                                onClick = {
                                    topMenu = false
                                    onLogout()
                                }
                            )
                        }
                        IconButton(onClick = { vm.refresh() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                        }
                        IconButton(onClick = { (context as? Activity)?.finish() }) {
                            Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "Exit")
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (selectMode) {
                BottomAppBar {
                    Text(
                        "${selectedIds.size} selected",
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            val chosen = state.files.filter { it.id in selectedIds }
                            val cacheable = chosen.filter {
                                fileExt(it.name) in VIDEO_EXTS || fileExt(it.name) == "pdf"
                            }
                            val skipped = chosen.size - cacheable.size
                            val pdfs = cacheable.filter { fileExt(it.name) == "pdf" }
                            val videos = cacheable.filter { fileExt(it.name) in VIDEO_EXTS }
                            if (videos.isNotEmpty()) {
                                downloadFiles(videos, OfflineFileEntity.TARGET_CACHE)
                            }
                            // PDFs cache as page images for the reader (see single-
                            // file menu), not as the raw file.
                            cachePdfs(pdfs)
                            if (pdfs.isNotEmpty()) {
                                scope.launch {
                                    snackbar.showSnackbar("Caching ${pdfs.size} PDF(s)…")
                                }
                            }
                            if (skipped > 0) {
                                scope.launch {
                                    snackbar.showSnackbar("$skipped file(s) not cacheable, skipped")
                                }
                            }
                        },
                        enabled = selectedIds.isNotEmpty()
                    ) { Text("Cache") }
                }
            }
        }
    ) { padding ->
        val body = Modifier.padding(padding)
        when {
            state.loading && state.folders.isEmpty() && state.files.isEmpty() -> {
                Box(body.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            }

            state.error != null && state.folders.isEmpty() && state.files.isEmpty() -> {
                Box(body.fillMaxSize(), Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(state.error ?: "error", color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = { vm.refresh() }) { Text("Retry") }
                    }
                }
            }

            else -> {
                LazyColumn(body.fillMaxSize()) {
                    items(state.folders, key = { "folder-${it.id}" }) { folder ->
                        var zipStatus by remember { mutableStateOf<String?>(null) }
                        LaunchedEffect(expandedMenuId, folder.id) {
                            if (expandedMenuId == folder.id) {
                                runCatching { api.zipStatus(folder.id) }
                                    .onSuccess { zipStatus = it }
                            }
                        }
                        ListItem(
                            headlineContent = {
                                Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            leadingContent = {
                                Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary)
                            },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = {
                                        expandedMenuId =
                                            if (expandedMenuId == folder.id) null else folder.id
                                    }) {
                                        Icon(Icons.Default.MoreVert, "Folder menu")
                                    }
                                    Icon(Icons.Default.ChevronRight, null)
                                }
                            },
                            modifier = Modifier.clickable {
                                if (selectMode) return@clickable
                                vm.openFolder(folder)
                            }
                        )
                        HorizontalDivider()

                        DropdownMenu(
                            expanded = expandedMenuId == folder.id,
                            onDismissRequest = { expandedMenuId = null }
                        ) {
                            when (zipStatus) {
                                null -> DropdownMenuItem(
                                    text = { Text("Loading…") },
                                    enabled = false,
                                    onClick = {}
                                )

                                "none" -> DropdownMenuItem(
                                    text = { Text("Create zip") },
                                    leadingIcon = { Icon(Icons.Default.Archive, null) },
                                    onClick = {
                                        expandedMenuId = null
                                        scope.launch {
                                            try {
                                                api.createZip(folder.id)
                                                zipStatus = "pending"
                                                snackbar.showSnackbar("Zip task queued")
                                            } catch (e: Exception) {
                                                snackbar.showSnackbar(e.message ?: "Zip failed")
                                            }
                                        }
                                    }
                                )

                                "done" -> {
                                    DropdownMenuItem(
                                        text = { Text("Download zip") },
                                        leadingIcon = { Icon(Icons.Default.FileDownload, null) },
                                        onClick = {
                                            expandedMenuId = null
                                            downloadFiles(
                                                listOf(
                                                    FileItem(
                                                        id = "zip:${folder.id}",
                                                        name = "${folder.name}.zip",
                                                        size = 0
                                                    )
                                                ),
                                                OfflineFileEntity.TARGET_SAVE
                                            )
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete zip") },
                                        leadingIcon = { Icon(Icons.Default.Delete, null) },
                                        onClick = {
                                            expandedMenuId = null
                                            scope.launch {
                                                try {
                                                    api.deleteZip(folder.id)
                                                    zipStatus = "none"
                                                    snackbar.showSnackbar("Zip deleted")
                                                } catch (e: Exception) {
                                                    snackbar.showSnackbar(e.message ?: "Delete failed")
                                                }
                                            }
                                        }
                                    )
                                }

                                "pending", "zipping" -> DropdownMenuItem(
                                    text = { Text("Zipping…") },
                                    enabled = false,
                                    onClick = {}
                                )

                                else -> DropdownMenuItem(
                                    text = { Text("Zip: $zipStatus") },
                                    leadingIcon = { Icon(Icons.Default.Archive, null) },
                                    onClick = {
                                        expandedMenuId = null
                                        zipStatus = null // force a refresh on next open
                                    }
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Move") },
                                leadingIcon = { Icon(Icons.Default.DriveFileMove, null) },
                                onClick = {
                                    expandedMenuId = null
                                    moveRequest = MoveTarget(
                                        isFolder = true,
                                        id = folder.id,
                                        name = folder.name,
                                        parentId = state.current.id
                                    )
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Delete folder") },
                                leadingIcon = { Icon(Icons.Default.Delete, null) },
                                onClick = {
                                    expandedMenuId = null
                                    deleteRequest =
                                        DeleteRequest(true, folder.id, folder.name)
                                }
                            )
                        }
                    }
                    items(state.files, key = { "file-${it.id}" }) { file ->
                        val isVideo = fileExt(file.name) in VIDEO_EXTS
                        val isPdf = fileExt(file.name) == "pdf"
                        val prog = progressMap[file.id]
                        val cached = file.id in cachedIds
                        val pdfProg = if (isPdf) pdfProgressMap[file.id] else null
                        val pdfFailed = isPdf && file.id in pdfFailedIds
                        val pdfDone = isPdf && file.id in pdfDoneIds
                        val videoFailed = isVideo && file.id in videoFailedIds
                        ListItem(
                            headlineContent = {
                                Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                val tc = transcodeStatuses[file.id]
                                val base = when {
                                    prog != null ->
                                        "Downloading ${formatSize(prog.received)}" +
                                            (if (prog.total > 0) " / ${formatSize(prog.total)}" else "")

                                    pdfProg != null ->
                                        if (pdfProg.total > 0) {
                                            "Caching pages ${pdfProg.cached}/${pdfProg.total}"
                                        } else "Caching pages…"

                                    else -> formatSize(file.size)
                                }
                                Text(
                                    when {
                                        pdfFailed || videoFailed -> "$base · cache failed"
                                        tc == "pending" || tc == "transcoding" -> "$base · transcoding…"
                                        tc == "done" -> "$base · transcoded"
                                        else -> base
                                    }
                                )
                            },
                            leadingContent = {
                                if (selectMode) {
                                    Checkbox(
                                        checked = file.id in selectedIds,
                                        onCheckedChange = { checked ->
                                            selectedIds = if (checked) selectedIds + file.id
                                            else selectedIds - file.id
                                        }
                                    )
                                } else {
                                    Icon(Icons.Default.InsertDriveFile, null)
                                }
                            },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    when {
                                        selectMode -> {}

                                        prog != null -> Text(
                                            if (prog.total > 0) {
                                                "${(prog.received * 100 / prog.total).toInt()}%"
                                            } else "…",
                                            style = MaterialTheme.typography.labelMedium,
                                            modifier = Modifier.padding(end = 8.dp)
                                        )

                                        pdfProg != null -> Text(
                                            if (pdfProg.total > 0) {
                                                "${pdfProg.cached}/${pdfProg.total}"
                                            } else "…",
                                            style = MaterialTheme.typography.labelMedium,
                                            modifier = Modifier.padding(end = 8.dp)
                                        )

                                        (isVideo && cached) || pdfDone -> Icon(
                                            Icons.Default.CheckCircle,
                                            "Cached",
                                            tint = CACHED_GREEN
                                        )

                                        pdfFailed || videoFailed -> Icon(
                                            Icons.Default.Error,
                                            "Cache failed",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    if (!selectMode) {
                                        IconButton(onClick = {
                                            expandedMenuId =
                                                if (expandedMenuId == file.id) null else file.id
                                        }) {
                                            Icon(Icons.Default.MoreVert, "File menu")
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.clickable {
                                if (selectMode) {
                                    selectedIds = if (file.id in selectedIds) selectedIds - file.id
                                    else selectedIds + file.id
                                } else {
                                    when (fileExt(file.name)) {
                                        in VIDEO_EXTS -> scope.launch {
                                            playingLocal = app.downloader.cachedPath(file.id)
                                            playingFolderId = state.current.id
                                            playingFolderName = state.current.name
                                            playingSkipIntro = state.skipIntro
                                            playingSkipOutro = state.skipOutro
                                            playingPlaylist = buildPlaylist()
                                            playingFile = file
                                        }

                                        "pdf" -> {
                                            readingFolderId = state.current.id
                                            readingFolderName = state.current.name
                                            readingChapters =
                                                state.files.filter { f -> fileExt(f.name) == "pdf" }
                                            readingFile = file
                                        }

                                        else -> expandedMenuId = file.id
                                    }
                                }
                            }
                        )
                        HorizontalDivider()

                        DropdownMenu(
                            expanded = expandedMenuId == file.id,
                            onDismissRequest = { expandedMenuId = null }
                        ) {
                            if (isVideo) {
                                DropdownMenuItem(
                                    text = { Text("Play") },
                                    leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
                                    onClick = {
                                        expandedMenuId = null
                                        scope.launch {
                                            playingLocal = app.downloader.cachedPath(file.id)
                                            playingFolderId = state.current.id
                                            playingFolderName = state.current.name
                                            playingSkipIntro = state.skipIntro
                                            playingSkipOutro = state.skipOutro
                                            playingPlaylist = buildPlaylist()
                                            playingFile = file
                                        }
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Download") },
                                leadingIcon = { Icon(Icons.Default.FileDownload, null) },
                                onClick = {
                                    expandedMenuId = null
                                    downloadFiles(listOf(file), OfflineFileEntity.TARGET_SAVE)
                                }
                            )
                            if (isVideo || isPdf) {
                                val pdfCached = isPdf && file.id in pdfDoneIds
                                val pdfCaching = isPdf && pdfProgressMap.containsKey(file.id)
                                val videoCached = isVideo && cached
                                val videoCaching = isVideo && prog != null
                                val cacheFailed =
                                    (isPdf && file.id in pdfFailedIds) ||
                                        (isVideo && file.id in videoFailedIds)
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            when {
                                                pdfCached || videoCached -> "Remove cache"
                                                pdfCaching || videoCaching -> "Caching…"
                                                cacheFailed -> "Retry cache"
                                                else -> "Cache"
                                            }
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            when {
                                                pdfCached || videoCached -> Icons.Default.Delete
                                                else -> Icons.Default.DownloadForOffline
                                            },
                                            null
                                        )
                                    },
                                    enabled = !pdfCaching && !videoCaching,
                                    onClick = {
                                        expandedMenuId = null
                                        when {
                                            isPdf && pdfCached -> scope.launch {
                                                app.pdfCache.deletePdfCache(file.id)
                                                snackbar.showSnackbar("PDF cache removed")
                                            }

                                            isVideo && videoCached -> {
                                                app.downloader.deleteCache(file.id)
                                                scope.launch {
                                                    snackbar.showSnackbar("Cache removed")
                                                }
                                            }

                                            isPdf -> {
                                                // PDFs cache as page images for the
                                                // reader, not as the raw file.
                                                cachePdfs(listOf(file))
                                                scope.launch {
                                                    snackbar.showSnackbar("Caching PDF pages…")
                                                }
                                            }

                                            // Failed items re-enter the queue (enqueue
                                            // only skips ST_DONE) and resume from .part.
                                            else -> downloadFiles(
                                                listOf(file), OfflineFileEntity.TARGET_CACHE
                                            )
                                        }
                                    }
                                )
                            }
                            if (isVideo) {
                                val tc = transcodeStatuses[file.id]
                                DropdownMenuItem(
                                    text = {
                                        Text(if (tc == "done") "Delete transcode" else "Transcode")
                                    },
                                    leadingIcon = { Icon(Icons.Default.Movie, null) },
                                    onClick = {
                                        expandedMenuId = null
                                        startTranscode(file)
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Share") },
                                leadingIcon = { Icon(Icons.Default.Share, null) },
                                onClick = {
                                    expandedMenuId = null
                                    shareFile(file)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Move") },
                                leadingIcon = { Icon(Icons.Default.DriveFileMove, null) },
                                onClick = {
                                    expandedMenuId = null
                                    moveRequest = MoveTarget(
                                        isFolder = false,
                                        id = file.id,
                                        name = file.name,
                                        parentId = state.current.id
                                    )
                                }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Delete") },
                                leadingIcon = { Icon(Icons.Default.Delete, null) },
                                onClick = {
                                    expandedMenuId = null
                                    deleteRequest = DeleteRequest(false, file.id, file.name)
                                }
                            )
                        }
                    }
                    val p = state.pagination
                    if (p != null && state.files.size < p.totalFiles) {
                        item(key = "load-more") {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                Alignment.Center
                            ) {
                                if (state.loadingMore) {
                                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                } else {
                                    OutlinedButton(onClick = { vm.loadMore() }) { Text("Load more") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Jump in/out settings (per-folder skip intro/outro seconds)
    if (showSkipDialog) {
        fun fmt(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        var introText by remember { mutableStateOf(fmt(state.skipIntro)) }
        var outroText by remember { mutableStateOf(fmt(state.skipOutro)) }
        AlertDialog(
            onDismissRequest = { showSkipDialog = false },
            title = { Text("Jump in/out") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        "Videos in this folder skip the intro/outro automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = introText,
                        onValueChange = { introText = it },
                        label = { Text("Skip intro (seconds)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = outroText,
                        onValueChange = { outroText = it },
                        label = { Text("Skip outro (seconds)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val intro = introText.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                    val outro = outroText.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                    scope.launch {
                        try {
                            Logger.i(
                                "Browse",
                                "save skip folder=${state.current.id} intro=$intro outro=$outro"
                            )
                            api.setFolderSkip(state.current.id, intro, outro)
                            vm.setSkip(intro, outro)
                            showSkipDialog = false
                            snackbar.showSnackbar("Jump settings saved")
                        } catch (e: Exception) {
                            Logger.e("Browse", "save skip failed", e)
                            snackbar.showSnackbar(e.message ?: "Save failed")
                        }
                    }
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showSkipDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Move destination picker
    moveRequest?.let { req ->
        MoveDialog(
            isFolder = req.isFolder,
            itemId = req.id,
            itemName = req.name,
            startParentId = req.parentId,
            api = api,
            onDismiss = { moveRequest = null },
            onMoved = {
                moveRequest = null
                vm.load(1)
                scope.launch { snackbar.showSnackbar("Moved \"${req.name}\"") }
            }
        )
    }

    // Delete transcode cache confirmation
    clearTranscodeRequest?.let { f ->
        AlertDialog(
            onDismissRequest = { clearTranscodeRequest = null },
            title = { Text("Delete transcode cache?") },
            text = { Text("The transcoded version of \"${f.name}\" will be removed.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        try {
                            Logger.i("Browse", "clear transcode ${f.id}")
                            api.cancelTranscode(f.id)
                            transcodeStatuses = transcodeStatuses - f.id
                            clearTranscodeRequest = null
                            snackbar.showSnackbar("Transcode cache deleted")
                        } catch (e: Exception) {
                            clearTranscodeRequest = null
                            snackbar.showSnackbar(e.message ?: "Delete failed")
                        }
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { clearTranscodeRequest = null }) { Text("Cancel") }
            }
        )
    }

    // Delete confirmation
    deleteRequest?.let { req ->        AlertDialog(
            onDismissRequest = { deleteRequest = null },
            title = { Text(if (req.isFolder) "Delete folder?" else "Delete file?") },
            text = { Text("\"${req.name}\" will be deleted permanently.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        try {
                            Logger.i("Browse", "delete ${if (req.isFolder) "folder" else "file"} ${req.id}")
                            if (req.isFolder) api.deleteFolder(req.id) else api.deleteFile(req.id)
                            deleteRequest = null
                            vm.load(1)
                            snackbar.showSnackbar("Deleted")
                        } catch (e: Exception) {
                            deleteRequest = null
                            snackbar.showSnackbar(e.message ?: "Delete failed")
                        }
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteRequest = null }) { Text("Cancel") }
            }
        )
    }

    // Transcode preset picker
    transcodeFile?.let { tf ->
        val presets = transcodePresets
        AlertDialog(
            onDismissRequest = { transcodeFile = null },
            title = { Text("Transcode") },
            text = {
                Column {
                    Text(tf.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                    if (presets == null) {
                        CircularProgressIndicator(Modifier.size(28.dp))
                    } else {
                        presets.forEach { (name, preset) ->
                            TextButton(onClick = {
                                scope.launch {
                                    try {
                                        Logger.i("Browse", "transcode ${tf.id} preset=$name")
                                        api.submitTranscode(tf.id, name)
                                        transcodeStatuses =
                                            transcodeStatuses + (tf.id to "pending")
                                        transcodeFile = null
                                        snackbar.showSnackbar("Transcode queued (see Tasks)")
                                    } catch (e: Exception) {
                                        transcodeFile = null
                                        snackbar.showSnackbar(e.message ?: "Transcode failed")
                                    }
                                }
                            }) {
                                Text("$name  ·  ${preset.resolution}p  ·  crf ${preset.crf}")
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { transcodeFile = null }) { Text("Cancel") }
            }
        )
    }

    playingFile?.let { file ->
        PlayerScreen(
            file = file,
            folderId = playingFolderId,
            folderName = playingFolderName,
            session = app.session,
            progressStore = app.progressStore,
            syncClient = app.syncClient,
            localPath = playingLocal,
            playlist = playingPlaylist,
            skipIntroSec = playingSkipIntro,
            skipOutroSec = playingSkipOutro,
            onClose = {
                playingFile = null
                playingLocal = null
                playingPlaylist = null
                // The player's final save lands in Room right after disposal;
                // give it a beat, then push so the server sees the exit state.
                pushProgress(delayMs = 1_000)
            }
        )
    }

    readingFile?.let { file ->
        PdfScreen(
            file = file,
            folderId = readingFolderId,
            folderName = readingFolderName,
            chapters = readingChapters,
            api = api,
            readStore = app.readStore,
            cache = app.pdfCache,
            onClose = {
                readingFile = null
                // Same pattern as the player: final save lands right after
                // disposal, then push so the server sees the exit state.
                pushProgress(delayMs = 1_000)
            }
        )
    }

    if (showHistory) {
        HistoryScreen(
            api = api,
            progressStore = app.progressStore,
            readStore = app.readStore,
            onBack = { showHistory = false },
            onPlay = { item ->
                showHistory = false
                scope.launch {
                    // Offline-first: play straight from the local record + cache when possible.
                    val local = app.downloader.cachedPath(item.fileId)
                    if (local != null) {
                        Logger.i("History", "offline play file=${item.fileId} via local cache")
                        // Full episode list + skip settings when the server is
                        // reachable; this folder's cached videos otherwise.
                        val play = loadFolderPlay(item.folderId)
                        playingLocal = local
                        playingFolderId = item.folderId
                        playingFolderName = item.folderName
                        playingSkipIntro = play?.skipIntro ?: 0.0
                        playingSkipOutro = play?.skipOutro ?: 0.0
                        playingPlaylist = play?.episodes
                        playingFile = FileItem(id = item.fileId, name = item.fileName, size = 0)
                    } else {
                        vm.openHistory(item) { msg ->
                            scope.launch {
                                snackbar.showSnackbar("Cannot open (not cached, network needed): $msg")
                            }
                        }
                    }
                }
            },
            onRead = { item ->
                showHistory = false
                scope.launch {
                    Logger.i("History", "read file=${item.fileId} page=${item.page}")
                    val fallback = FileItem(id = item.fileId, name = item.fileName, size = 0)
                    readingFolderId = item.folderId
                    readingFolderName = item.folderName
                    readingChapters = loadFolderPdfs(item.folderId, fallback)
                    readingFile = fallback
                }
            }
        )
    }

    if (showOffline) {
        OfflineScreen(
            downloader = app.downloader,
            pdfCache = app.pdfCache,
            onBack = { showOffline = false },
            onPlay = { item ->
                showOffline = false
                scope.launch {
                    val play = loadFolderPlay(item.folderId)
                    playingLocal = item.path
                    playingFolderId = item.folderId
                    playingFolderName = item.folderName
                    playingSkipIntro = play?.skipIntro ?: 0.0
                    playingSkipOutro = play?.skipOutro ?: 0.0
                    playingPlaylist = play?.episodes
                    playingFile = FileItem(id = item.fileId, name = item.name, size = item.size)
                }
            },
            onOpenPdf = { item ->
                showOffline = false
                scope.launch {
                    Logger.i("Offline", "open pdf file=${item.fileId} folder=${item.folderId}")
                    val fallback = FileItem(id = item.fileId, name = item.name, size = 0)
                    readingFolderId = item.folderId
                    readingFolderName = ""
                    readingChapters = loadFolderPdfs(item.folderId, fallback)
                    readingFile = fallback
                }
            }
        )
    }

    if (showTasks) {
        TasksScreen(api = api, onBack = { showTasks = false })
    }

    if (showShares) {
        SharesScreen(api = api, session = app.session, onBack = { showShares = false })
    }
    }
}
