package com.kiftd.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.FolderBrief
import com.kiftd.app.data.FolderItem
import com.kiftd.app.util.Logger
import kotlinx.coroutines.launch

/**
 * mv-style destination picker: navigate folders (path bar + list with ".."),
 * then move the item there without renaming it.
 */
@Composable
fun MoveDialog(
    isFolder: Boolean,
    itemId: String,
    itemName: String,
    startParentId: String,
    api: ApiClient,
    onDismiss: () -> Unit,
    onMoved: () -> Unit
) {
    var targetId by remember {
        mutableStateOf(if (startParentId.isEmpty()) "root" else startParentId)
    }
    var breadcrumb by remember { mutableStateOf<List<FolderBrief>>(emptyList()) }
    var subfolders by remember { mutableStateOf<List<FolderItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun loadDir(id: String) {
        loading = true
        error = null
        try {
            val resp = api.folders(id, pageSize = 1000)
            subfolders = resp.folders
            breadcrumb = resp.breadcrumb
            targetId = id
        } catch (e: Exception) {
            Logger.e("Move", "load dir=$id failed", e)
            error = e.message ?: "load failed"
        } finally {
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        Logger.i("Move", "open kind=${if (isFolder) "folder" else "file"} id=$itemId")
        loadDir(startParentId.ifEmpty { "root" })
    }

    // Path text: ROOT / a / b (breadcrumb includes current folder as last element)
    val pathText = if (targetId == "root") {
        "ROOT"
    } else {
        breadcrumb.joinToString(" / ") { it.name }.ifEmpty { "ROOT" }
    }

    // ".." target: root has no parent; breadcrumb last element is the current dir
    val parentId = when {
        targetId == "root" -> null
        breadcrumb.size <= 1 -> "root"
        else -> breadcrumb[breadcrumb.size - 2].id
    }

    // A folder cannot be moved into itself
    val visibleFolders = if (isFolder) subfolders.filter { it.id != itemId } else subfolders

    val atStart = targetId == (startParentId.ifEmpty { "root" })

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Text(
                "Move \"${itemName}\"",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        pathText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    if (loading) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalArrangement = Arrangement.Center
                        ) { CircularProgressIndicator(Modifier.height(24.dp), strokeWidth = 2.dp) }
                    } else {
                        parentId?.let { p ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { scope.launch { loadDir(p) } }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Folder, null)
                                Spacer(Modifier.width(8.dp))
                                Text("..", style = MaterialTheme.typography.bodyMedium)
                            }
                            HorizontalDivider()
                        }
                        if (visibleFolders.isEmpty() && parentId == null) {
                            Text(
                                "No subfolders",
                                Modifier.padding(16.dp),
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        visibleFolders.forEach { f ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { scope.launch { loadDir(f.id) } }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Folder,
                                    null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    f.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            HorizontalDivider()
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    "Move to: $pathText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline
                )
                error?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    scope.launch {
                        busy = true
                        error = null
                        try {
                            val target = if (targetId == "root") "" else targetId
                            Logger.i("Move", "confirm id=$itemId -> target=${target.ifEmpty { "root" }}")
                            if (isFolder) api.moveFolder(itemId, target)
                            else api.moveFile(itemId, target)
                            onMoved()
                        } catch (e: Exception) {
                            Logger.e("Move", "move failed", e)
                            error = e.message ?: "Move failed"
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy && !loading && !atStart
            ) { Text("Move") }
        },
        dismissButton = {
            TextButton(onClick = { if (!busy) onDismiss() }) { Text("Cancel") }
        }
    )
}
