package com.kiftd.app.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.kiftd.app.KiftdApp
import com.kiftd.app.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps downloads alive while the app is backgrounded. The actual work lives
 * in [Downloader]; this service only owns the foreground notification and
 * stops itself once the queue has been idle briefly.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watchJob: kotlinx.coroutines.Job? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIF_ID, buildNotification("Preparing downloads…", -1))
        val app = application as KiftdApp
        val downloader = app.downloader
        val pdfCache = app.pdfCache
        Logger.i("DownloadService", "started")

        watchJob = scope.launch {
            var idleSince = 0L
            while (true) {
                val active = downloader.progress.value.values.toList()
                val running = downloader.running.value
                // PDF page-cache runs in PdfCacheManager's own scope; without this
                // check the service would idle-stop and Android could kill a
                // 10+ minute caching job mid-flight.
                val pdfActive = pdfCache.progress.value.isNotEmpty()
                if (active.isEmpty() && !running && !pdfActive) {
                    if (idleSince == 0L) idleSince = SystemClock.elapsedRealtime()
                    else if (SystemClock.elapsedRealtime() - idleSince >= 1500) break
                } else {
                    idleSince = 0L
                    val nm = getSystemService(NotificationManager::class.java)
                    val current = active.lastOrNull()
                    // Detailed PDF progress lives in PdfCacheManager's own
                    // notification; here only reflect video/file downloads to
                    // avoid two notifications reporting the same numbers.
                    nm.notify(
                        NOTIF_ID,
                        if (current == null) {
                            // PDF caching is the only active work: keep a generic
                            // ongoing notification so the foreground service stays
                            // legal without duplicating the PDF progress text.
                            buildNotification("kiftd downloads", -1)
                        } else {
                            val text = if (active.size > 1) {
                                "${current.name} (+${active.size - 1} more)"
                            } else current.name
                            buildNotification(text, percentOf(current))
                        }
                    )
                }
                delay(500)
            }
            Logger.i("DownloadService", "queue idle, stopping")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        watchJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun percentOf(p: Downloader.TaskProgress): Int =
        if (p.total > 0) ((p.received * 100) / p.total).toInt().coerceIn(0, 100) else -1

    private fun buildNotification(text: String, percent: Int): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("kiftd downloads")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
        if (percent >= 0) builder.setProgress(100, percent, false)
        else builder.setProgress(0, 0, true)
        return builder.build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL,
                "Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "File download progress" }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL = "kiftd_downloads"
        private const val NOTIF_ID = 42

        fun start(context: Context) {
            val intent = Intent(context, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }
    }
}
