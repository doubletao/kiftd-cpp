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
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.PlayProgressEntity
import com.kiftd.app.data.ProgressStore
import com.kiftd.app.data.ReadProgressEntity
import com.kiftd.app.data.ReadProgressStore
import com.kiftd.app.util.Logger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.launch

internal fun formatTime(totalSeconds: Double): String {
    val s = totalSeconds.toLong().coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

// updated_at is stored as UTC "YYYY-MM-DD HH:MM:SS"; render it in the device's local time
internal fun formatUtcLocal(utc: String): String {
    if (utc.length != 19) return utc
    return try {
        val src = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        SimpleDateFormat("MM-dd HH:mm", Locale.US).format(src.parse(utc) ?: Date())
    } catch (_: Exception) {
        utc
    }
}

// Merged video + PDF history (web PlayHistoryView semantics): one list sorted
// by updated_at desc, distinguished by a type icon and progress column.
private sealed interface HistoryEntry {
    val updatedAt: String

    data class Video(val record: PlayProgressEntity) : HistoryEntry {
        override val updatedAt: String get() = record.updatedAt
    }

    data class Read(val record: ReadProgressEntity) : HistoryEntry {
        override val updatedAt: String get() = record.updatedAt
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    api: ApiClient,
    progressStore: ProgressStore,
    readStore: ReadProgressStore,
    onBack: () -> Unit,
    onPlay: (PlayProgressEntity) -> Unit,
    onRead: (ReadProgressEntity) -> Unit
) {
    var entries by remember { mutableStateOf<List<HistoryEntry>?>(null) }
    var menuEntry by remember { mutableStateOf<HistoryEntry?>(null) }
    var deleteTarget by remember { mutableStateOf<HistoryEntry?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        Logger.i("History", "loading play + read history")
        val videos = progressStore.getAllSorted().map { HistoryEntry.Video(it) }
        val reads = readStore.getAllSorted().map { HistoryEntry.Read(it) }
        // UTC "YYYY-MM-DD HH:MM:SS" strings sort chronologically.
        entries = (videos + reads).sortedByDescending { it.updatedAt }
    }

    // Online-only delete: the server record must go first, otherwise the next
    // sync would merge it back; offline therefore fails with a snackbar.
    fun performDelete(target: HistoryEntry) {
        scope.launch {
            try {
                when (target) {
                    is HistoryEntry.Video -> {
                        api.deletePlayHistory(target.record.folderId)
                        progressStore.delete(target.record.folderId)
                    }

                    is HistoryEntry.Read -> {
                        api.deleteReadHistory(target.record.folderId)
                        readStore.delete(target.record.folderId)
                    }
                }
                entries = entries?.filterNot { it === target }
                Logger.i("History", "deleted record updated=${target.updatedAt}")
            } catch (e: Exception) {
                Logger.e("History", "delete failed", e)
                snackbar.showSnackbar("Delete failed (online required): ${e.message}")
            }
        }
    }

    @Composable
    fun recordMenu(entry: HistoryEntry) {
        Box {
            IconButton(onClick = { menuEntry = entry }) {
                Icon(Icons.Default.MoreVert, "Record menu")
            }
            DropdownMenu(
                expanded = menuEntry === entry,
                onDismissRequest = { menuEntry = null }
            ) {
                DropdownMenuItem(
                    text = { Text("Delete") },
                    leadingIcon = { Icon(Icons.Default.Delete, null) },
                    onClick = {
                        menuEntry = null
                        deleteTarget = entry
                    }
                )
            }
        }
    }

    BackHandler { onBack() }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete record") },
            text = { Text("Delete this history record?") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    performDelete(target)
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("History") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { padding ->
        val body = Modifier.padding(padding)
        val list = entries
        if (list == null) {
            Box(body.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        } else if (list.isEmpty()) {
            Box(body.fillMaxSize(), Alignment.Center) { Text("No history yet") }
        } else {
            LazyColumn(body.fillMaxSize()) {
                items(list, key = { e ->
                    when (e) {
                        is HistoryEntry.Video -> "v:${e.record.folderId}"
                        is HistoryEntry.Read -> "r:${e.record.folderId}"
                    }
                }) { entry ->
                    when (entry) {
                        is HistoryEntry.Video -> {
                            val item = entry.record
                            ListItem(
                                leadingContent = { Icon(Icons.Default.Movie, null) },
                                headlineContent = {
                                    Text(
                                        item.fileName.ifEmpty { item.fileId.take(8) },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        listOfNotNull(
                                            item.folderName.takeIf { it.isNotEmpty() },
                                            "${formatTime(item.position)} / ${formatTime(item.duration)}",
                                            formatUtcLocal(item.updatedAt)
                                        ).joinToString(" · "),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                trailingContent = { recordMenu(entry) },
                                modifier = Modifier.clickable {
                                    Logger.i(
                                        "History",
                                        "open folder=${item.folderId} file=${item.fileId} pos=${item.position}"
                                    )
                                    onPlay(item)
                                }
                            )
                        }

                        is HistoryEntry.Read -> {
                            val item = entry.record
                            ListItem(
                                leadingContent = { Icon(Icons.Default.InsertDriveFile, null) },
                                headlineContent = {
                                    Text(
                                        item.fileName.ifEmpty { item.fileId.take(8) },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        listOfNotNull(
                                            item.folderName.takeIf { it.isNotEmpty() },
                                            "page ${item.page} / ${item.totalPages}",
                                            formatUtcLocal(item.updatedAt)
                                        ).joinToString(" · "),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                trailingContent = { recordMenu(entry) },
                                modifier = Modifier.clickable {
                                    Logger.i(
                                        "History",
                                        "read folder=${item.folderId} file=${item.fileId} page=${item.page}"
                                    )
                                    onRead(item)
                                }
                            )
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
