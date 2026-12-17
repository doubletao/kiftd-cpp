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
import androidx.compose.ui.text.style.TextOverflow
import com.kiftd.app.data.PlayProgressEntity
import com.kiftd.app.data.ProgressStore
import com.kiftd.app.util.Logger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    progressStore: ProgressStore,
    onBack: () -> Unit,
    onPlay: (PlayProgressEntity) -> Unit
) {
    var records by remember { mutableStateOf<List<PlayProgressEntity>?>(null) }

    LaunchedEffect(Unit) {
        Logger.i("History", "loading play history")
        records = progressStore.getAllSorted()
    }

    BackHandler { onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Play history") },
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
            Box(body.fillMaxSize(), Alignment.Center) { Text("No history yet") }
        } else {
            LazyColumn(body.fillMaxSize()) {
                items(list, key = { it.folderId }) { item ->
                    ListItem(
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
                        modifier = Modifier.clickable {
                            Logger.i(
                                "History",
                                "open folder=${item.folderId} file=${item.fileId} pos=${item.position}"
                            )
                            onPlay(item)
                        }
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}
