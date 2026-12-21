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

    init {
        scope.launch { _doneIds.value = dao.getDoneIds().toSet() }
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
                try {
                    // All pages already on disk (e.g. the process died before the
                    // status write): finish without touching the network.
                    val row = dao.get(fileId)
                    val onDisk = existingPages(fileId)
                    if (row != null && row.totalPages > 0 && onDisk.size >= row.totalPages) {
                        dao.setStatus(fileId, PdfCacheEntity.ST_DONE)
                        _doneIds.value = _doneIds.value + fileId
                        Logger.i("PdfCache", "cache file=$fileId already complete (${onDisk.size})")
                        return@withLock
                    }
                    val meta = api.pdfPages(fileId)
                    saveMeta(fileId, folderId, name, meta)
                    dirFor(fileId).mkdirs()
                    var cached = existingPages(fileId).size
                    publish(fileId, CacheProgress(name, cached, meta.pages))
                    var failed = false
                    for (n in 1..meta.pages) {
                        if (pagePathIfExists(fileId, n) != null) continue
                        try {
                            downloadPage(fileId, n)
                        } catch (e: Exception) {
                            Logger.e("PdfCache", "page $n failed: ${e.message}")
                            failed = true
                            break
                        }
                        cached = existingPages(fileId).size
                        publish(fileId, CacheProgress(name, cached, meta.pages))
                    }
                    val status = if (failed) PdfCacheEntity.ST_FAILED else PdfCacheEntity.ST_DONE
                    dao.setStatus(fileId, status)
                    if (status == PdfCacheEntity.ST_DONE) _doneIds.value = _doneIds.value + fileId
                    Logger.i(
                        "PdfCache",
                        "cache file=$fileId status=$status cached=${existingPages(fileId).size}/${meta.pages}"
                    )
                } catch (e: Exception) {
                    Logger.e("PdfCache", "cache failed file=$fileId: ${e.message}")
                } finally {
                    _progress.value = _progress.value - fileId
                    cancelNotification()
                }
            }
        }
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

    companion object {
        private const val CHANNEL = "kiftd_downloads"
        private const val NOTIF_ID = 43
    }
}
