package com.kiftd.app.data

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import com.kiftd.app.util.Logger
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request

/**
 * Background download engine: offline video cache (app-private) and
 * save-to-Downloads (public). Downloads always land in a private .part file
 * first (resume via HTTP Range), then the finished part is either renamed
 * into the offline cache or copied into public storage.
 */
class Downloader(
    private val api: ApiClient,
    private val db: AppDatabase,
    private val context: Context
) {
    private val dao get() = db.offlineFileDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    data class TaskProgress(val fileId: String, val name: String, val received: Long, val total: Long)

    /** fileId -> in-flight progress (only downloading entries) */
    val progress = MutableStateFlow<Map<String, TaskProgress>>(emptyMap())

    /** fileIds with a completed offline cache (source of truth: DB) */
    val cachedIds = MutableStateFlow<Set<String>>(emptySet())

    /** fileIds whose last cache attempt failed (status = ST_FAILED, target = TARGET_CACHE) */
    val failedIds = MutableStateFlow<Set<String>>(emptySet())

    /** true while the queue worker is draining; the foreground service watches this */
    val running = MutableStateFlow(false)

    private val queue = ArrayDeque<OfflineFileEntity>()
    private var worker: kotlinx.coroutines.Job? = null

    init {
        scope.launch {
            refreshCachedIds()
            failedIds.value = dao.getFailedIds().toSet()
        }
    }

    /** Queue items for download. Suspending: once it returns the queue is populated and the worker kicked. */
    suspend fun enqueue(items: List<FileItem>, folderId: String, folderName: String, target: Int) {
        var added = 0
        for (item in items) {
            val existing = dao.get(item.id)
            if (existing != null && existing.status == OfflineFileEntity.ST_DONE &&
                existing.target == target
            ) {
                continue
            }
            // A stale part larger than the known size would corrupt a resume
            partFile(item.id).let { if (it.exists() && it.length() > item.size) it.delete() }
            val rec = OfflineFileEntity(
                fileId = item.id,
                folderId = folderId,
                folderName = folderName,
                name = item.name,
                size = item.size,
                status = OfflineFileEntity.ST_DOWNLOADING,
                target = target
            )
            dao.upsert(rec)
            synchronized(queue) { queue.addLast(rec) }
            if (rec.target == OfflineFileEntity.TARGET_CACHE) {
                failedIds.value = failedIds.value - item.id
            }
            added++
        }
        Logger.i("Downloader", "enqueue added=$added target=$target queue=${queue.size}")
        kick()
    }

    fun deleteCache(fileId: String) {
        scope.launch {
            Logger.i("Downloader", "delete cache file=$fileId")
            val rec = dao.get(fileId)
            rec?.path?.takeIf { it.isNotEmpty() }?.let { runCatching { File(it).delete() } }
            partFile(fileId).delete()
            dao.delete(fileId)
            refreshCachedIds()
        }
    }

    suspend fun cachedPath(fileId: String): String? {
        val rec = dao.get(fileId) ?: return null
        return if (rec.status == OfflineFileEntity.ST_DONE && rec.target == OfflineFileEntity.TARGET_CACHE &&
            rec.path.isNotEmpty() && File(rec.path).exists()
        ) rec.path else null
    }

    suspend fun getCached(): List<OfflineFileEntity> = dao.getCompletedCache()

    private suspend fun refreshCachedIds() {
        cachedIds.value = dao.getCachedIds().toSet()
    }

    private fun partFile(fileId: String): File {
        val dir = File(context.filesDir, "offline").apply { mkdirs() }
        return File(dir, "$fileId.part")
    }

    private fun kick() {
        if (worker?.isActive == true) return
        worker = scope.launch { runQueue() }
    }

    private suspend fun runQueue() {
        running.value = true
        Logger.i("Downloader", "worker start")
        var failedCount = 0
        while (true) {
            val task = synchronized(queue) { queue.removeFirstOrNull() } ?: break
            try {
                downloadWithRetry(task)
                if (task.target == OfflineFileEntity.TARGET_CACHE) {
                    failedIds.value = failedIds.value - task.fileId
                }
            } catch (e: Exception) {
                Logger.e("Downloader", "fail ${task.name}", e)
                dao.upsert(task.copy(status = OfflineFileEntity.ST_FAILED))
                if (task.target == OfflineFileEntity.TARGET_CACHE) {
                    failedIds.value = failedIds.value + task.fileId
                }
                failedCount++
            } finally {
                progress.value = progress.value - task.fileId
            }
        }
        running.value = false
        refreshCachedIds()
        // The foreground progress notification is removed when the service idles
        // out; without a failure notice the user reads "notification gone" as success.
        if (failedCount > 0) notifyFailed(failedCount)
        Logger.i("Downloader", "worker done, queue empty, failed=$failedCount")
    }

    /**
     * One download attempt with retries for transient network errors (connection
     * abort, DNS blips). Session expiry and 4xx client errors fail fast — retrying
     * cannot fix them. The .part file keeps partial bytes so a retry resumes.
     */
    private suspend fun downloadWithRetry(task: OfflineFileEntity) {
        val delays = longArrayOf(1_000L, 3_000L)
        var lastError: Exception? = null
        for (attempt in 0..delays.size) {
            if (attempt > 0) delay(delays[attempt - 1])
            try {
                download(task)
                return
            } catch (e: Exception) {
                if (!isRetryable(e)) throw e
                Logger.w("Downloader", "${task.name} attempt ${attempt + 1} failed: ${e.message}")
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("downloadWithRetry: no attempt made")
    }

    private fun isRetryable(e: Exception): Boolean {
        val msg = e.message ?: return true
        if (msg == "session expired") return false
        // ApiException("HTTP 4xx") — client errors won't fix themselves
        return !msg.startsWith("HTTP 4")
    }

    /** Post a visible failure after the queue drains; separate id so the service's progress notif (42) and PDF's (43) are untouched. */
    private fun notifyFailed(count: Int) {
        val nm = context.getSystemService(android.app.NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) return
        if (nm.getNotificationChannel(FAIL_CHANNEL) == null) {
            nm.createNotificationChannel(
                android.app.NotificationChannel(
                    FAIL_CHANNEL,
                    "Download errors",
                    android.app.NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val n = NotificationCompat.Builder(context, FAIL_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(if (count == 1) "Download failed" else "$count downloads failed")
            .setContentText("Network error — tap Cache to resume")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(
                        if (count == 1) {
                            "A download failed with a network error. Partial data is kept; tap Cache again to resume."
                        } else {
                            "$count downloads failed with a network error. Partial data is kept; tap Cache again to resume."
                        }
                    )
            )
            .setAutoCancel(true)
            .build()
        nm.notify(FAIL_NOTIF_ID, n)
    }

    private suspend fun download(task: OfflineFileEntity) {
        val part = partFile(task.fileId)
        var offset = if (part.exists()) part.length() else 0L
        if (task.size > 0 && offset > task.size) {
            part.delete()
            offset = 0L
        }

        // Zip archives download through the per-folder endpoint (id is "zip:<folderId>")
        val url = if (task.fileId.startsWith("zip:")) {
            "${api.serverUrl()}/api/folders/${task.fileId.removePrefix("zip:")}/zip/download"
        } else {
            "${api.serverUrl()}/api/files/${task.fileId}/download"
        }
        val builder = Request.Builder().url(url)
        if (offset > 0) builder.header("Range", "bytes=$offset-")
        Logger.i(
            "Downloader",
            "GET ${task.fileId} offset=$offset size=${task.size} target=${task.target} name=${task.name}"
        )

        var finalTotal = task.size
        api.http.newCall(builder.build()).execute().use { resp ->
            when (resp.code) {
                206 -> {}
                200 -> {
                    // Server ignored the Range header: restart from scratch
                    if (offset > 0) Logger.w("Downloader", "server sent 200, restarting from 0")
                    offset = 0
                }

                401 -> throw ApiException("session expired")
                else -> throw ApiException("HTTP ${resp.code}")
            }

            // Prefer Content-Range total, fall back to Content-Length
            val contentRange = resp.header("Content-Range")
            val rangeTotal = contentRange?.substringAfterLast('/', "")?.toLongOrNull()
            val total = rangeTotal
                ?: resp.header("Content-Length")?.toLongOrNull()?.let { if (resp.code == 200) it else it + offset }
                ?: -1L
            if (total > 0) finalTotal = total

            val body = resp.body ?: throw ApiException("empty body")
            var received = offset
            var lastTick = 0L
            body.byteStream().use { input ->
                FileOutputStream(part, offset > 0).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        received += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastTick >= 400) {
                            lastTick = now
                            progress.value = progress.value +
                                (task.fileId to TaskProgress(task.fileId, task.name, received, finalTotal))
                        }
                    }
                    out.flush()
                }
            }
            progress.value = progress.value +
                (task.fileId to TaskProgress(task.fileId, task.name, received, finalTotal))
        }

        val length = part.length()
        if (task.size > 0 && length != task.size) {
            throw ApiException("size mismatch: got $length want ${task.size}")
        }

        if (task.target == OfflineFileEntity.TARGET_CACHE) {
            val dest = File(context.filesDir, "offline/${task.fileId}")
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) throw ApiException("rename failed")
            dao.upsert(task.copy(status = OfflineFileEntity.ST_DONE, path = dest.absolutePath, size = length))
        } else {
            val uri = saveToPublicDownloads(task.name, part)
            part.delete()
            dao.upsert(task.copy(status = OfflineFileEntity.ST_DONE, path = uri ?: "", size = length))
        }
        Logger.i("Downloader", "done ${task.name} bytes=$length target=${task.target}")
    }

    /** Copy the finished part into the public Download/kiftd folder. Returns a display path/uri. */
    private fun saveToPublicDownloads(name: String, src: File): String? {
        return if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType(name))
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/kiftd"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { it.copyTo(out) }
            } ?: return null
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri.toString()
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "kiftd"
            ).apply { mkdirs() }
            val dest = File(dir, name)
            src.copyTo(dest, overwrite = true)
            dest.absolutePath
        }
    }

    private fun mimeType(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    companion object {
        // Shared with PdfCacheManager so both failures land in one audible channel.
        private const val FAIL_CHANNEL = "kiftd_download_errors"
        private const val FAIL_NOTIF_ID = 44
    }
}
