package com.kiftd.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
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
import com.kiftd.app.util.Logger
import kotlinx.coroutines.launch

internal data class BrowseUiState(
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val stack: List<FolderBrief> = listOf(FolderBrief("root", "ROOT")),
    val folders: List<FolderItem> = emptyList(),
    val files: List<FileItem> = emptyList(),
    val pagination: Pagination? = null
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
                        pagination = resp.pagination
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
}

private val VIDEO_EXTS = setOf(
    "mp4", "mkv", "avi", "mov", "webm", "flv", "ts", "m4v",
    "rmvb", "wmv", "mpg", "mpeg", "3gp", "rm", "f4v"
)

private fun fileExt(name: String): String = name.substringAfterLast('.', "").lowercase()

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> "%.1f KB".format(bytes / (1L shl 10).toDouble())
    else -> "$bytes B"
}

private val CACHED_GREEN = Color(0xFF2E7D32)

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
    val app = remember(context) { context.applicationContext as KiftdApp }
    var playingFile by remember { mutableStateOf<FileItem?>(null) }
    var playingLocal by remember { mutableStateOf<String?>(null) }
    // Playback context is captured at open time so progress is saved to the
    // record's own folder even when jumping straight from history (no navigation).
    var playingFolderId by remember { mutableStateOf("") }
    var playingFolderName by remember { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(false) }
    var showOffline by remember { mutableStateOf(false) }
    var selectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }

    val progressMap by app.downloader.progress.collectAsState()
    val cachedIds by app.downloader.cachedIds.collectAsState()

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> Logger.i("Browse", "POST_NOTIFICATIONS granted=$granted") }

    fun downloadFiles(files: List<FileItem>) {
        if (files.isEmpty()) return
        val folderId = state.current.id
        val folderName = state.current.name
        val videos = files.filter { fileExt(it.name) in VIDEO_EXTS }
        val others = files.filterNot { fileExt(it.name) in VIDEO_EXTS }
        Logger.i(
            "Browse",
            "download queued videos=${videos.size} others=${others.size} folder=$folderName"
        )
        scope.launch {
            if (videos.isNotEmpty()) {
                app.downloader.enqueue(videos, folderId, folderName, OfflineFileEntity.TARGET_CACHE)
            }
            if (others.isNotEmpty()) {
                app.downloader.enqueue(others, folderId, folderName, OfflineFileEntity.TARGET_SAVE)
            }
            DownloadService.start(context)
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            selectMode = false
            selectedIds = emptySet()
            snackbar.showSnackbar("Queued ${files.size} file(s) for download")
        }
    }

    LaunchedEffect(state.files, vm.pendingPlayFileId) {
        val id = vm.pendingPlayFileId ?: return@LaunchedEffect
        state.files.find { it.id == id }?.let {
            playingFolderId = state.current.id
            playingFolderName = state.current.name
            playingFile = it
            vm.pendingPlayFileId = null
        }
    }

    BackHandler(enabled = playingFile == null && !showHistory && !showOffline) {
        if (selectMode) {
            selectMode = false
            selectedIds = emptySet()
        } else if (state.canGoBack) {
            vm.goBack()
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
                        IconButton(onClick = { selectMode = true }) {
                            Icon(Icons.Default.PlaylistAddCheck, contentDescription = "Select")
                        }
                        IconButton(onClick = { showOffline = true }) {
                            Icon(Icons.Default.Storage, contentDescription = "Offline cache")
                        }
                        IconButton(onClick = { showHistory = true }) {
                            Icon(Icons.Default.History, contentDescription = "History")
                        }
                        IconButton(onClick = {
                            val result = Logger.exportToDownloads(context)
                            scope.launch {
                                snackbar.showSnackbar(
                                    result.fold(
                                        { "Log saved to Download/$it" },
                                        { "Log export failed: ${it.message}" }
                                    )
                                )
                            }
                        }) {
                            Icon(Icons.Default.FileDownload, contentDescription = "Export log")
                        }
                        IconButton(onClick = { vm.refresh() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                        }
                        IconButton(onClick = { onLogout() }) {
                            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = "Logout")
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
                        onClick = { downloadFiles(state.files.filter { it.id in selectedIds }) },
                        enabled = selectedIds.isNotEmpty()
                    ) { Text("Download") }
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
                        ListItem(
                            headlineContent = {
                                Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            leadingContent = {
                                Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary)
                            },
                            trailingContent = { Icon(Icons.Default.ChevronRight, null) },
                            modifier = Modifier.clickable {
                                if (selectMode) return@clickable
                                vm.openFolder(folder)
                            }
                        )
                        HorizontalDivider()
                    }
                    items(state.files, key = { "file-${it.id}" }) { file ->
                        val isVideo = fileExt(file.name) in VIDEO_EXTS
                        val prog = progressMap[file.id]
                        val cached = file.id in cachedIds
                        ListItem(
                            headlineContent = {
                                Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                when {
                                    prog != null -> Text(
                                        "Downloading ${formatSize(prog.received)}" +
                                            (if (prog.total > 0) " / ${formatSize(prog.total)}" else "")
                                    )

                                    else -> Text(formatSize(file.size))
                                }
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
                                when {
                                    selectMode -> {}

                                    prog != null -> Text(
                                        if (prog.total > 0) "${(prog.received * 100 / prog.total).toInt()}%" else "…",
                                        style = MaterialTheme.typography.labelMedium
                                    )

                                    cached && isVideo -> Icon(
                                        Icons.Default.CheckCircle,
                                        "Cached",
                                        tint = CACHED_GREEN
                                    )

                                    else -> IconButton(onClick = { downloadFiles(listOf(file)) }) {
                                        Icon(
                                            if (isVideo) Icons.Default.DownloadForOffline
                                            else Icons.Default.FileDownload,
                                            "Download"
                                        )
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
                                            playingFile = file
                                        }

                                        "pdf" -> scope.launch {
                                            snackbar.showSnackbar("PDF viewer arrives in M5")
                                        }

                                        else -> downloadFiles(listOf(file))
                                    }
                                }
                            }
                        )
                        HorizontalDivider()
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

    playingFile?.let { file ->
        PlayerScreen(
            file = file,
            folderId = playingFolderId,
            folderName = playingFolderName,
            session = app.session,
            progressStore = app.progressStore,
            localPath = playingLocal,
            onClose = {
                playingFile = null
                playingLocal = null
            }
        )
    }

    if (showHistory) {
        HistoryScreen(
            progressStore = app.progressStore,
            onBack = { showHistory = false },
            onPlay = { item ->
                showHistory = false
                scope.launch {
                    // Offline-first: play straight from the local record + cache when possible.
                    val local = app.downloader.cachedPath(item.fileId)
                    if (local != null) {
                        Logger.i("History", "offline play file=${item.fileId} via local cache")
                        playingLocal = local
                        playingFolderId = item.folderId
                        playingFolderName = item.folderName
                        playingFile = FileItem(id = item.fileId, name = item.fileName, size = 0)
                    } else {
                        vm.openHistory(item) { msg ->
                            scope.launch {
                                snackbar.showSnackbar("Cannot open (not cached, network needed): $msg")
                            }
                        }
                    }
                }
            }
        )
    }

    if (showOffline) {
        OfflineScreen(
            downloader = app.downloader,
            onBack = { showOffline = false },
            onPlay = { item ->
                showOffline = false
                playingLocal = item.path
                playingFolderId = item.folderId
                playingFolderName = item.folderName
                playingFile = FileItem(id = item.fileId, name = item.name, size = item.size)
            }
        )
    }
    }
}
