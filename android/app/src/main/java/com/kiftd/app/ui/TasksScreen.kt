package com.kiftd.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Movie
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
import androidx.compose.ui.unit.dp
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.TranscodeTask
import com.kiftd.app.util.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(api: ApiClient, onBack: () -> Unit) {
    var tasks by remember { mutableStateOf<List<TranscodeTask>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    suspend fun load() {
        try {
            tasks = api.transcodeTasks()
            error = null
        } catch (e: Exception) {
            error = e.message ?: "load failed"
        }
    }

    LaunchedEffect(Unit) {
        Logger.i("Tasks", "loading task list")
        load()
        while (true) {
            delay(3_000)
            load()
        }
    }

    BackHandler { onBack() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Server tasks") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { padding ->
        val body = Modifier.padding(padding)
        val list = tasks
        when {
            list == null && error == null -> Box(body.fillMaxSize(), Alignment.Center) {
                CircularProgressIndicator()
            }

            list == null -> Box(body.fillMaxSize(), Alignment.Center) {
                Text(error ?: "error", color = MaterialTheme.colorScheme.error)
            }

            list.isEmpty() -> Box(body.fillMaxSize(), Alignment.Center) {
                Text("No transcode or zip tasks")
            }

            else -> LazyColumn(body.fillMaxSize()) {
                items(list, key = { it.key }) { task ->
                    ListItem(
                        headlineContent = {
                            Text(task.fileName.ifEmpty { task.fileId.take(8) }, maxLines = 1)
                        },
                        supportingContent = {
                            Text(
                                listOfNotNull(
                                    if (task.kind == "zip") "zip" else "video",
                                    task.status,
                                    task.preset.takeIf { it.isNotEmpty() },
                                    task.error?.takeIf { it.isNotEmpty() }
                                ).joinToString(" · "),
                                maxLines = 2
                            )
                        },
                        leadingContent = {
                            Icon(
                                if (task.kind == "zip") Icons.Default.Archive
                                else Icons.Default.Movie,
                                null,
                                tint = when (task.status) {
                                    "done" -> MaterialTheme.colorScheme.primary
                                    "failed" -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.secondary
                                }
                            )
                        },
                        trailingContent = {
                            if (task.status != "done" || task.kind == "video") {
                                IconButton(onClick = {
                                    scope.launch {
                                        try {
                                            Logger.i(
                                                "Tasks",
                                                "remove ${task.kind} ${task.fileId ?: task.folderId}"
                                            )
                                            if (task.kind == "zip") api.deleteZip(task.folderId)
                                            else api.cancelTranscode(task.fileId)
                                            load()
                                        } catch (e: Exception) {
                                            snackbar.showSnackbar(e.message ?: "remove failed")
                                        }
                                    }
                                }) {
                                    Icon(Icons.Default.Delete, "Remove")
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
