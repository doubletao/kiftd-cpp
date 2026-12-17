package com.kiftd.app.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kiftd.app.KiftdApp
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.FileItem
import com.kiftd.app.data.FolderBrief
import com.kiftd.app.data.FolderItem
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

    /** Rebuild the folder stack from the server breadcrumb and open the history file. */
    fun openHistory(item: PlayProgressEntity) {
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

private fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> "%.1f KB".format(bytes / (1L shl 10).toDouble())
    else -> "$bytes B"
}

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
    var showHistory by remember { mutableStateOf(false) }

    LaunchedEffect(state.files, vm.pendingPlayFileId) {
        val id = vm.pendingPlayFileId ?: return@LaunchedEffect
        state.files.find { it.id == id }?.let {
            playingFile = it
            vm.pendingPlayFileId = null
        }
    }

    BackHandler(enabled = state.canGoBack && playingFile == null && !showHistory) { vm.goBack() }

    Box(Modifier.fillMaxSize()) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(state.current.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (state.canGoBack) {
                        IconButton(onClick = { vm.goBack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                actions = {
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
            )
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
                            modifier = Modifier.clickable { vm.openFolder(folder) }
                        )
                        HorizontalDivider()
                    }
                    items(state.files, key = { "file-${it.id}" }) { file ->
                        ListItem(
                            headlineContent = {
                                Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = { Text(formatSize(file.size)) },
                            leadingContent = { Icon(Icons.Default.InsertDriveFile, null) },
                            modifier = Modifier.clickable {
                                when (val ext = fileExt(file.name)) {
                                    in VIDEO_EXTS -> playingFile = file
                                    "pdf" -> scope.launch {
                                        snackbar.showSnackbar("PDF viewer arrives in M5")
                                    }

                                    else -> scope.launch {
                                        snackbar.showSnackbar("Download arrives in M4")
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
            folderId = state.current.id,
            folderName = state.current.name,
            session = app.session,
            progressStore = app.progressStore,
            onClose = { playingFile = null }
        )
    }

    if (showHistory) {
        HistoryScreen(
            progressStore = app.progressStore,
            onBack = { showHistory = false },
            onPlay = { item ->
                showHistory = false
                vm.openHistory(item)
            }
        )
    }
    }
}
