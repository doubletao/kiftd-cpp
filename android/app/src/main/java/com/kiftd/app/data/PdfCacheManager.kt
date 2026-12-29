package com.kiftd.app.data

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.kiftd.app.util.Logger
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Downloads PDF page images (rendered by the server) into
 * filesDir/pdf_cache/<fileId>/<n>.jpg so the reader works offline.
 *
 * Resume semantics: an existing page file counts as cached, so re-tapping
 * Cache after a failure/network drop continues where it stopped.
 */
class PdfCacheManager(
    private val api: ApiClient,
    private val db: AppDatabase,
    private val context: Context
) {
    private val dao get() = db.pdfCacheDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    data class CacheProgress(val name: String, val cached: Int, val total: Int)

    private val _progress = MutableStateFlow<Map<String, CacheProgress>>(emptyMap())
    val progress: StateFlow<Map<String, CacheProgress>> = _progress

    private val _doneIds = MutableStateFlow<Set<String>>(emptySet())
    val doneIds: StateFlow<Set<String>> = _doneIds

    /** fileIds whose last cache attempt failed (status = ST_FAILED). */
    private val _failedIds = MutableStateFlow<Set<String>>(emptySet())
    val failedIds: StateFlow<Set<String>> = _failedIds

    init {
        scope.launch {
            _doneIds.value = dao.getDoneIds().toSet()
            _failedIds.value = dao.getFailedIds().toSet()
        }
    }

    fun dirFor(fileId: String): File = File(context.filesDir, "pdf_cache/$fileId")

    fun pageFile(fileId: String, page: Int): File = File(dirFor(fileId), "$page.jpg")

    /** Page numbers already on disk for a file (O(dir listing)). */
    fun existingPages(fileId: String): Set<Int> {
        val files = dirFor(fileId).listFiles() ?: return emptySet()
        return files.mapNotNull { it.name.removeSuffix(".jpg").toIntOrNull() }.toSet()
    }

    fun pagePathIfExists(fileId: String, page: Int): String? {
        val f = pageFile(fileId, page)
        return if (f.exists() && f.length() > 0) f.absolutePath else null
    }

    suspend fun getCachedMeta(fileId: String): PdfCacheEntity? = dao.get(fileId)

    /** All fully-cached PDFs (status = DONE), for the offline list. */
    suspend fun getCompleted(): List<PdfCacheEntity> = dao.getDone()

    /**
     * Remove a PDF's page-image cache: DB row + filesDir/pdf_cache/<fileId>/.
     * Also clears it from the in-memory done/failed sets so the UI updates.
     */
    suspend fun deletePdfCache(fileId: String) {
        dao.delete(fileId)
        runCatching { dirFor(fileId).deleteRecursively() }
        _doneIds.value = _doneIds.value - fileId
        _failedIds.value = _failedIds.value - fileId
        Logger.i("PdfCache", "deleted cache file=$fileId")
    }

    /** Persist page geometry so the reader can open offline before pages are cached. */
    suspend fun saveMeta(fileId: String, folderId: String, name: String, meta: PdfPagesMeta) {
        val existing = dao.get(fileId)
        dao.upsert(
            PdfCacheEntity(
                fileId = fileId,
                folderId = folderId,
                name = name,
                totalPages = meta.pages,
                status = existing?.status ?: PdfCacheEntity.ST_CACHING,
                width = meta.width,
                heights = meta.heights.joinToString(",")
            )
        )
    }

    /** Queue a full download of every page image. Safe to call again to resume. */
    fun cacheAll(fileId: String, folderId: String, name: String) {
        if (_progress.value.containsKey(fileId)) return
        // placeholder so the UI shows "caching" (and blocks double-taps) while
        // this job waits for the mutex or fetches the page count.
        _progress.value = _progress.value + (fileId to CacheProgress(name, 0, 0))
        scope.launch {
            mutex.withLock {
                var status = PdfCacheEntity.ST_FAILED
                var meta: PdfPagesMeta? = null
                try {
                    // All pages already on disk (e.g. the process died before the
                    // status write): finish without touching the network.
                    val row = dao.get(fileId)
                    val onDisk = existingPages(fileId)
                    if (row != null && row.totalPages > 0 && onDisk.size >= row.totalPages) {
                        status = PdfCacheEntity.ST_DONE
                        dao.setStatus(fileId, PdfCacheEntity.ST_DONE)
                        _doneIds.value = _doneIds.value + fileId
                        _failedIds.value = _failedIds.value - fileId
                        Logger.i("PdfCache", "cache file=$fileId already complete (${onDisk.size})")
                        return@withLock
                    }
                    meta = api.pdfPages(fileId)
                    saveMeta(fileId, folderId, name, meta)
                    dirFor(fileId).mkdirs()
                    var cached = existingPages(fileId).size
                    publish(fileId, CacheProgress(name, cached, meta.pages))
                    var failed = false
                    for (n in 1..meta.pages) {
                        if (pagePathIfExists(fileId, n) != null) continue
                        if (!downloadPageWithRetry(fileId, n)) {
                            Logger.e("PdfCache", "page $n failed after retries")
                            failed = true
                            break
                        }
                        cached = existingPages(fileId).size
                        publish(fileId, CacheProgress(name, cached, meta.pages))
                    }
                    status = if (failed) PdfCacheEntity.ST_FAILED else PdfCacheEntity.ST_DONE
                    dao.setStatus(fileId, status)
                    if (status == PdfCacheEntity.ST_DONE) {
                        _doneIds.value = _doneIds.value + fileId
                        _failedIds.value = _failedIds.value - fileId
                    } else {
                        _failedIds.value = _failedIds.value + fileId
                    }
                    Logger.i(
                        "PdfCache",
                        "cache file=$fileId status=$status cached=${existingPages(fileId).size}/${meta.pages}"
                    )
                } catch (e: Exception) {
                    Logger.e("PdfCache", "cache failed file=$fileId: ${e.message}")
                    // Persist failure so the UI shows the failed state instead of
                    // silently looking like "never tried".
                    runCatching {
                        if (dao.get(fileId) != null) {
                            dao.setStatus(fileId, PdfCacheEntity.ST_FAILED)
                            _failedIds.value = _failedIds.value + fileId
                        }
                    }
                } finally {
                    _progress.value = _progress.value - fileId
                    if (status == PdfCacheEntity.ST_DONE) {
                        cancelNotification()
                    } else {
                        // Keep the notification but flip it to an error the user
                        // can act on — silent cancel reads as "download finished".
                        notifyFailed(name, existingPages(fileId).size, meta?.pages ?: 0)
                    }
                }
            }
        }
    }

    /** Download one page, retrying transient network failures (connection abort, DNS). */
    private suspend fun downloadPageWithRetry(fileId: String, page: Int): Boolean {
        val delays = longArrayOf(1_000L, 3_000L)
        for (attempt in 0..delays.size) {
            if (attempt > 0) delay(delays[attempt - 1])
            try {
                downloadPage(fileId, page)
                return true
            } catch (e: Exception) {
                Logger.w("PdfCache", "page $page attempt ${attempt + 1} failed: ${e.message}")
            }
        }
        return false
    }

    private fun publish(fileId: String, p: CacheProgress) {
        _progress.value = _progress.value + (fileId to p)
        notifyProgress(p)
    }

    private suspend fun downloadPage(fileId: String, page: Int) = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(api.pdfPageUrl(fileId, page)).build()
        api.http.newCall(req).execute().use { resp ->
            if (resp.code != 200) throw IOException("HTTP ${resp.code}")
            val bytes = resp.body?.bytes() ?: throw IOException("empty body")
            if (bytes.isEmpty()) throw IOException("empty body")
            val target = pageFile(fileId, page)
            val tmp = File(target.parentFile, "${page}.${System.currentTimeMillis()}.part")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        }
    }

    private fun notifyProgress(p: CacheProgress) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                android.app.NotificationChannel(
                    CHANNEL,
                    "Downloads",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val pct = if (p.total > 0) p.cached * 100 / p.total else 0
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Caching PDF")
            .setContentText("${p.name} (${p.cached}/${p.total})")
            .setProgress(100, pct, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        nm.notify(NOTIF_ID, n)
    }

    private fun cancelNotification() {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.cancel(NOTIF_ID)
    }

    /** Replace the progress notification with a visible failure the user can act on. */
    private fun notifyFailed(name: String, cached: Int, total: Int) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        // Separate channel: the progress channel is IMPORTANCE_LOW (silent), but a
        // failure must be noticeable or the user reads "notification gone" as success.
        if (nm.getNotificationChannel(FAIL_CHANNEL) == null) {
            nm.createNotificationChannel(
                android.app.NotificationChannel(
                    FAIL_CHANNEL,
                    "Download errors",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val where = if (total > 0) " ($cached/$total pages saved)" else ""
        val n = NotificationCompat.Builder(context, FAIL_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("PDF cache failed")
            .setContentText("$name$where — tap Cache to resume")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("$name$where — network error while caching. Pages already saved are kept; tap Cache again to resume.")
            )
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_ID, n)
    }

    companion object {
        private const val CHANNEL = "kiftd_downloads"
        private const val FAIL_CHANNEL = "kiftd_download_errors"
        private const val NOTIF_ID = 43
    }
}
